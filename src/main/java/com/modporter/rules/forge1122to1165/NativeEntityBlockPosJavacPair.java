package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Replaces just the old stock BlockPos(Entity) coordinate argument of a fresh allocation. */
final class NativeEntityBlockPosJavacPair {
    private static final String BOX="net.minecraft.util.math.BlockPos",ENTITY="net.minecraft.entity.Entity";
    private static final List<String> AXES=List.of("getPosX","getPosY","getPosZ");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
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
                throw new IllegalArgumentException("Native Entity-to-BlockPos attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var box=Objects.requireNonNull(task.getElements().getTypeElement(BOX));
            var entity=Objects.requireNonNull(task.getElements().getTypeElement(ENTITY));
            check(trees.getPath(box)==null&&trees.getPath(entity)==null);
            if(legacy){
                for(var coordinate:List.of("posX","posY","posZ"))
                    check(entity.getEnclosedElements().stream().anyMatch(m->m.getKind()==ElementKind.FIELD
                        &&m.getSimpleName().contentEquals(coordinate)&&m.asType().getKind()==TypeKind.DOUBLE
                        &&m.getModifiers().contains(Modifier.PUBLIC)&&!m.getModifiers().contains(Modifier.STATIC)));
            }
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                var consumed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                new TreePathScanner<Void,Void>(){
                    Element symbol(TreePath p){return trees.getElement(p);}
                    ExecutableElement exec(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    boolean exact(TypeMirror t,TypeElement expected){return t instanceof DeclaredType d&&expected.equals(d.asElement());}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    Element stable(TreePath p){
                        var kind=p.getLeaf();var e=symbol(p);
                        check(kind instanceof IdentifierTree id&&e instanceof VariableElement
                            &&(e.getKind()==ElementKind.LOCAL_VARIABLE||e.getKind()==ElementKind.PARAMETER)
                            &&task.getTypes().isSubtype(e.asType(),entity.asType())&&span(kind).equals(id.getName().toString()));
                        return e;
                    }
                    boolean targetGetter(ExecutableElement f,int index){
                        return entity.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals(AXES.get(index))
                            &&f.getParameters().isEmpty()&&f.getReturnType().getKind()==TypeKind.DOUBLE
                            &&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))
                            &&!f.getModifiers().contains(Modifier.STATIC);
                    }
                    @Override public Void visitNewClass(NewClassTree n,Void v){
                        var p=getCurrentPath();var f=exec(p);
                        // javac attributes the constructor of an anonymous allocation to the
                        // synthetic subclass; use the explicitly allocated native supertype to hold it.
                        boolean legacyOwner=box.equals(f.getEnclosingElement())||
                            (n.getClassBody()!=null&&box.equals(symbol(child(p,n.getIdentifier()))));
                        if(legacyOwner&&legacy&&f.getParameters().size()==1
                            &&exact(f.getParameters().get(0).asType(),entity)){
                            check(f.getModifiers().contains(Modifier.PUBLIC)&&n.getArguments().size()==1
                                &&n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty());
                            var a=n.getArguments().get(0);var bind=stable(child(p,a));var r=span(a);
                            sites.add(symbolKey(bind));
                            edits.add(new Edit(start(a),end(a),r,String.join(", ",AXES.stream().map(x->r+"."+x+"()").toList())));
                        }else if(!legacy&&box.equals(f.getEnclosingElement())&&f.getParameters().size()==3
                            &&f.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE)
                            &&n.getArguments().size()==3&&n.getArguments().get(0) instanceof MethodInvocationTree first
                            &&targetGetter(exec(child(p,first)),0)){
                            check(f.getModifiers().contains(Modifier.PUBLIC)&&n.getClassBody()==null
                                &&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty());
                            Element saved=null;
                            for(int i=0;i<3;i++){
                                var arg=n.getArguments().get(i);var q=child(p,arg);
                                check(arg instanceof MethodInvocationTree);
                                var c=(MethodInvocationTree)arg;var y=exec(q);
                                check(targetGetter(y,i)&&c.getArguments().isEmpty()&&c.getTypeArguments().isEmpty()
                                    &&c.getMethodSelect() instanceof MemberSelectTree);
                                var a=(MemberSelectTree)c.getMethodSelect();
                                var bound=stable(child(child(q,a),a.getExpression()));
                                if(saved==null)saved=bound;else check(saved.equals(bound));
                                check(consumed.add(arg));
                            }
                            sites.add(symbolKey(saved));
                        }else surrounding.add("new:"+signature(f));
                        return super.visitNewClass(n,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var f=exec(p);
                        if(!consumed.contains(t)){
                            String result=trees.getTypeMirror(p).toString().replaceAll("capture#[0-9]+ of ", "capture of ");
                            surrounding.add("invoke:"+signature(f)+":"+result);
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var p=getCurrentPath();var f=exec(p);
                        if(legacy&&box.equals(f.getEnclosingElement())&&f.getKind()==ElementKind.CONSTRUCTOR
                            &&f.getParameters().size()==1&&exact(f.getParameters().get(0).asType(),entity))check(false);
                        surrounding.add("ref:"+signature(f)); return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var e=exec(getCurrentPath());
                        surrounding.add("method:"+signature(e));return super.visitMethod(t,v);
                    }
                    String symbolKey(Element e){return signature(e)+":"+e.getKind();}
                }.scan(unit,null);
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static String signature(Element e){return e.getEnclosingElement()+":"+e.asType()+":"+e.getSimpleName();}
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected fresh native BlockPos(Entity) with one stable local stock Entity reference and three final target axis reads");}
}
