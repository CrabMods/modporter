package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Certifies primitive-only observation of a fresh stock integer structure box. */
final class NativeStructureBoundsJavacPair {
    private static final String OLD="net.minecraft.world.gen.structure.StructureBoundingBox",
        TARGET="net.minecraft.util.math.MutableBoundingBox";
    private static final Set<String> AXES=Set.of("minX","minY","minZ","maxX","maxY","maxZ");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        String owner=legacy?OLD:TARGET;
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native structure bounds attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var box=Objects.requireNonNull(task.getElements().getTypeElement(owner));
            check(trees.getPath(box)==null);
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var receivers=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var constructors=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var locals=new HashMap<Element,Integer>();
                class Scope extends TreePathScanner<Void,Void>{
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    void type(Tree t){
                        check(types.add(t));
                        if(!legacy)return;
                        int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());
                        String actual=raw.substring(a,b);
                        check(actual.equals(OLD)||actual.equals("StructureBoundingBox"));
                        edits.add(new Edit(a,b,actual,TARGET));
                    }
                    Element symbol(TreePath p){return trees.getElement(p);}
                    boolean exactBox(TypeMirror t){return t instanceof DeclaredType a&&box.equals(a.asElement());}
                    void constructor(TreePath p){
                        if(constructors.contains(p.getLeaf()))return;
                        check(p.getLeaf() instanceof NewClassTree);
                        var n=(NewClassTree)p.getLeaf();
                        check(n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty());
                        var e=symbol(p);check(e instanceof ExecutableElement f&&box.equals(f.getEnclosingElement())
                            &&f.getKind()==ElementKind.CONSTRUCTOR&&f.getModifiers().contains(Modifier.PUBLIC));
                        var args=((ExecutableElement)e).getParameters();
                        boolean array=args.size()==1&&args.get(0).asType() instanceof ArrayType a&&a.getComponentType().getKind()==TypeKind.INT;
                        check(array||(args.size()==6&&args.stream().allMatch(x->x.asType().getKind()==TypeKind.INT)));
                        type(n.getIdentifier()); constructors.add(n);
                        sites.add((array?"array":"six")+":"+n.getArguments().stream().map(Object::toString).toList());
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        if(t.getQualifiedIdentifier().toString().equals(owner)){
                            check(!t.isStatic()&&box.equals(symbol(child(getCurrentPath(),t.getQualifiedIdentifier()))));
                            if(legacy)type(t.getQualifiedIdentifier());
                            return null;
                        }
                        check(!t.getQualifiedIdentifier().toString().contains(owner));
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        if(e!=null&&exactBox(e.asType())){
                            check(e.getKind()==ElementKind.LOCAL_VARIABLE&&t.getInitializer() instanceof NewClassTree
                                &&t.getModifiers().getAnnotations().isEmpty()&&box.equals(symbol(child(p,t.getType()))));
                            locals.put(e,0); type(t.getType()); constructor(child(p,t.getInitializer()));
                            sites.add("local:"+t.getName());
                        }
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        if(e!=null&&box.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.FIELD){
                            check(AXES.contains(t.getIdentifier().toString()) && e.asType().getKind()==TypeKind.INT
                                && e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC));
                            var r=child(p,t.getExpression());
                            if(r.getLeaf() instanceof IdentifierTree){
                                var local=symbol(r);check(locals.containsKey(local));
                                locals.computeIfPresent(local,(k,n)->n+1);
                            }else constructor(r);
                            receivers.add(r.getLeaf());
                            sites.add("axis:"+t.getIdentifier());
                        }
                        return super.visitMemberSelect(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=symbol(getCurrentPath());check(e instanceof ExecutableElement);
                        if(box.equals(e.getEnclosingElement()))check(constructors.contains(t));
                        else surrounding.add("new:"+signature(e));
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var e=symbol(getCurrentPath());check(e instanceof ExecutableElement&&!box.equals(e.getEnclosingElement()));
                        surrounding.add("call:"+signature(e)+":"+trees.getTypeMirror(getCurrentPath()));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=symbol(getCurrentPath());check(e instanceof ExecutableElement&&!box.equals(e.getEnclosingElement()));
                        surrounding.add("ref:"+signature(e));return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var e=symbol(getCurrentPath());check(e instanceof ExecutableElement);
                        surrounding.add("method:"+signature(e));return super.visitMethod(t,v);
                    }
                    @Override public Void scan(Tree t,Void v){
                        if(t instanceof IdentifierTree||t instanceof MemberSelectTree){
                            var p=child(getCurrentPath(),t);var e=symbol(p);
                            if(box.equals(e))check(types.contains(t));
                            else if(e!=null&&exactBox(e.asType()))check(receivers.contains(t));
                        }
                        return super.scan(t,v);
                    }
                }
                new Scope().scan(unit,null);
                check(!constructors.isEmpty()&&locals.values().stream().allMatch(n->n>0));
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static String signature(Element e){return e.getEnclosingElement()+":"+e.asType()+":"+e.getSimpleName();}
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected exact fresh stock structure bounds observed only through the six integer coordinate fields");}
}
