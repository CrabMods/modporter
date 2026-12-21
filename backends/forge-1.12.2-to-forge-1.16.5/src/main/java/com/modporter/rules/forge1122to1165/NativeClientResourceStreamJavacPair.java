package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

final class NativeClientResourceStreamJavacPair {
    private static final String CLIENT="net.minecraft.client.Minecraft";
    private static final String LOCATION="net.minecraft.util.ResourceLocation";
    private static final String OLD="net.minecraft.client.resources.";
    private static final String TARGET="net.minecraft.resources.";
    record Edit(int start,int end,String before,String after) {}
    record Proof(List<Edit> edits,List<String> otherCalls,int reads) {}
    static Proof inspect(List<Path> cp,Map<String,String> inputs,String selected,boolean legacy) throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var pkg=legacy?OLD:TARGET;
        var access=legacy?"getMinecraft":"getInstance";
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var units=new ArrayList<JavaFileObject>();
            for(var input:inputs.entrySet())
                units.add(new SimpleJavaFileObject(new URI("string",null,"/"+input.getKey(),null),JavaFileObject.Kind.SOURCE) {
                    @Override public CharSequence getCharContent(boolean ignored){return input.getValue();}
                });
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,units);
            var sources=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException(d.getCode()+": "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            for(var role:List.of(CLIENT,LOCATION,pkg+"IResource",pkg+"IResourceManager")) {
                var authority=Objects.requireNonNull(task.getElements().getTypeElement(role));
                check(trees.getPath(authority)==null);
            }
            var edits=new ArrayList<Edit>();
            var outside=new ArrayList<String>();
            int[] reads={0};int[] readsOfStreams={0};
            for(var u:sources) {
                String relative=u.getSourceFile().toUri().getPath().substring(1);
                boolean relevant=selected.equals(relative);
                String raw=inputs.get(relative);
                var pos=trees.getSourcePositions();
                var proofCalls=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var allowedIds=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var locals=new HashSet<Element>();
                var count=new HashMap<Element,Integer>();
                new TreePathScanner<Void,Void>() {
                    Element symbol(Tree t){return trees.getElement(TreePath.getPath(u,t));}
                    String owner(Element e){return e!=null&&e.getEnclosingElement() instanceof TypeElement t?t.getQualifiedName().toString():"";}
                    boolean call(MethodInvocationTree t,String type,String name,String result,String... args) {
                        var e=symbol(t);
                        return e instanceof ExecutableElement m && owner(e).equals(type) &&
                            m.getSimpleName().contentEquals(name)&&m.getReturnType().toString().equals(result) &&
                            m.getParameters().stream().map(p->p.asType().toString()).toList().equals(List.of(args)) &&
                            t.getArguments().size()==args.length&&t.getTypeArguments().isEmpty();
                    }
                    MethodInvocationTree invoked(ExpressionTree x){check(x instanceof MethodInvocationTree);return (MethodInvocationTree)x;}
                    MemberSelectTree selected(MethodInvocationTree m) {check(m.getMethodSelect() instanceof MemberSelectTree);return (MemberSelectTree)m.getMethodSelect();}
                    void retoken(Tree t,String expected,String replacement) {
                        int a=Math.toIntExact(pos.getStartPosition(u,t)),b=Math.toIntExact(pos.getEndPosition(u,t));
                        check(a>=0&&b>a&&b<=raw.length()&&raw.substring(a,b).equals(expected));
                        edits.add(new Edit(a,b,expected,replacement));
                    }
                    boolean safeLocation(ExpressionTree x) {
                        if(!(x instanceof IdentifierTree))return false;
                        var v=symbol(x); if(!(v instanceof VariableElement) || v.getKind()!=ElementKind.FIELD ||
                            !v.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)) ||
                            !v.asType().toString().equals(LOCATION))return false;
                        var path=trees.getPath(v);
                        if(path==null||path.getCompilationUnit()!=u)return false;
                        var init=((VariableTree)path.getLeaf()).getInitializer();
                        if(!(init instanceof NewClassTree k)||k.getClassBody()!=null||k.getArguments().size()!=2||
                            !owner(symbol(k)).equals(LOCATION)||k.getEnclosingExpression()!=null)return false;
                        if(!(k.getArguments().get(0) instanceof LiteralTree n)||!(n.getValue() instanceof String namespace)||
                            !(k.getArguments().get(1) instanceof LiteralTree p)||!(p.getValue() instanceof String pathName))return false;
                        return namespace.matches("[a-z0-9_.-]{2,64}") && pathName.matches("[a-z0-9_./-]{1,4096}") &&
                            !pathName.startsWith("/") && !pathName.contains("..");
                    }
                    @Override public Void visitImport(ImportTree i,Void v){
                        var q=i.getQualifiedIdentifier();
                        if(q.toString().equals(pkg+"IResource")) {
                            check(relevant&&!i.isStatic());
                            if(legacy)retoken(q,OLD+"IResource",TARGET+"IResource");
                        } else check(!q.toString().contains("resources.IResource")&&!q.toString().equals(pkg+"*"));
                        return super.visitImport(i,v);
                    }
                    @Override public Void visitVariable(VariableTree x,Void v){
                        var e=symbol(x);
                        if(e!=null && e.asType().toString().equals(pkg+"IResource")) {
                            check(relevant&&e.getKind()==ElementKind.LOCAL_VARIABLE&&x.getType().toString().equals("IResource"));
                            var resource=invoked(x.getInitializer());
                            var manager=invoked(selected(resource).getExpression());
                            var client=invoked(selected(manager).getExpression());
                            check(call(resource,pkg+"IResourceManager","getResource",pkg+"IResource",LOCATION) &&
                                  call(manager,CLIENT,"getResourceManager",pkg+"IResourceManager") &&
                                  call(client,CLIENT,access,CLIENT) && symbol(client).getModifiers().contains(Modifier.STATIC));
                            var qualifier=symbol(selected(client).getExpression());
                            check(qualifier instanceof TypeElement q && q.getQualifiedName().contentEquals(CLIENT) &&
                                safeLocation(resource.getArguments().get(0)));
                            if(legacy)retoken(selected(client),"Minecraft.getMinecraft","Minecraft.getInstance");
                            allowedIds.add(x.getType());
                            proofCalls.add(resource);proofCalls.add(manager);proofCalls.add(client);
                            locals.add(e);count.put(e,0);reads[0]++;
                        }
                        return super.visitVariable(x,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree x,Void v){
                        var e=symbol(x);
                        if(e!=null&&(locals.contains(e)||e instanceof TypeElement type&&type.getQualifiedName().contentEquals(pkg+"IResource")))
                            check(allowedIds.contains(x));
                        return super.visitIdentifier(x,v);
                    }
                    @Override public Void visitLiteral(LiteralTree x,Void v){
                        if(relevant&&x.getValue() instanceof String s)
                            check(!s.equals(CLIENT)&&!s.contains("net.minecraft.client.resources.IResource")&&!s.contains("net.minecraft.resources.IResource"));
                        return super.visitLiteral(x,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree m,Void v){
                        if(!proofCalls.contains(m)) {
                            if(m.getMethodSelect() instanceof MemberSelectTree r && locals.contains(symbol(r.getExpression()))) {
                                check(call(m,pkg+"IResource","getInputStream","java.io.InputStream"));
                                allowedIds.add(r.getExpression());
                                var id=symbol(r.getExpression());count.put(id,count.get(id)+1);
                                readsOfStreams[0]++;
                            } else {
                                String who=owner(symbol(m));check(!who.equals(CLIENT)&&!who.startsWith(pkg));
                                var e=symbol(m);
                                outside.add(relative+":"+who+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                            }
                        }
                        return super.visitMethodInvocation(m,v);
                    }
                    @Override public Void visitNewClass(NewClassTree m,Void v){
                        var e=symbol(m);String who=owner(e);
                        check(!who.equals(CLIENT)&&!who.startsWith(pkg));
                        outside.add(relative+":"+who+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                        return super.visitNewClass(m,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree m,Void v){
                        String who=owner(symbol(m));check(!who.equals(CLIENT)&&!who.startsWith(pkg));
                        outside.add(relative+":"+who+"#"+symbol(m)+":"+trees.getTypeMirror(getCurrentPath()));
                        return super.visitMemberReference(m,v);
                    }
                }.scan(u,null);
                check(count.values().stream().allMatch(n->n==1));
            }
            check(reads[0]>0&&reads[0]==readsOfStreams[0]);
            if(legacy)check(edits.size()==reads[0]+1);
            return new Proof(List.copyOf(edits),List.copyOf(outside),reads[0]);
        }
    }
    private static void check(boolean okay){if(!okay)throw new IllegalArgumentException("Unproved closed stock client resource stream scope");}
}
