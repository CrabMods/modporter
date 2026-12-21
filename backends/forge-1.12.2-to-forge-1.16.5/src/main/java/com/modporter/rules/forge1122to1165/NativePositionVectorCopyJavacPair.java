package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Fresh position conversion, optionally followed by literal offsets, closed to scalar fields. */
final class NativePositionVectorCopyJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3d", NEW="net.minecraft.util.math.vector.Vector3d";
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
                throw new IllegalArgumentException("Native position vector copy attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var instances=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var refs=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var vectors=new HashMap<Element,Element>();
            var used=new HashSet<Element>();
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);
                check(top.getKind()==Tree.Kind.CLASS);
                var author=trees.getElement(TreePath.getPath(unit,top));
                new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return sym(q);
                        if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                    }
                    return null;
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String v){if(legacy)edits.add(new Edit(start(t),end(t),span(t),v));}
                void type(TreePath p){
                    var t=p.getLeaf();check(owner.equals(sym(p)));types.add(t);
                    var from=span(t);check(Set.of(legacy?OLD:NEW,legacy?"Vec3d":"Vector3d").contains(from));
                    edit(t,from.equals(OLD)?NEW:"Vector3d");
                }
                void owned(TreePath p){
                    while(p.getLeaf() instanceof ParenthesizedTree t)p=child(p,t.getExpression());
                    var t=p.getLeaf();var x=sym(p);var outer=method(p);
                    check(t instanceof IdentifierTree&&outer!=null&&outer.equals(vectors.get(x)));
                    refs.add(t);used.add(x);
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(sym(p))){check(!t.isStatic());type(p);}
                    return super.visitImport(t,v);
                }
                boolean methodShape(ExecutableElement e,String name,boolean isStatic) {
                    return owner.equals(e.getEnclosingElement()) && e.getSimpleName().contentEquals(name)
                        &&e.getModifiers().contains(Modifier.PUBLIC) && e.getModifiers().contains(Modifier.STATIC)==isStatic;
                }
                boolean isVectorIntegerParameter(ExecutableElement e) {
                    return e.getParameters().size()==1 && e.getParameters().get(0).asType().toString()
                        .equals(legacy?"net.minecraft.util.math.Vec3i":"net.minecraft.util.math.vector.Vector3i");
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&e.asType().toString().equals(owner.toString())){
                        var outer=method(p);
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&p.getParentPath().getLeaf() instanceof BlockTree
                            &&t.getInitializer()!=null&&outer!=null&&author.equals(outer.getEnclosingElement())
                            &&t.getModifiers().getAnnotations().isEmpty());
                        type(child(p,t.getType())); vectors.put(e,outer);
                        var initializer=child(p,t.getInitializer());
                        var core=initializer;
                        var around=span(t.getInitializer()); check(!around.contains("/*")&&!around.contains("//"));
                        var offsets=new ArrayList<String>();
                        if(core.getLeaf() instanceof MethodInvocationTree offset &&
                                methodShape(fn(core),legacy?"addVector":"add",false)){
                            var fn=fn(core);
                            check(fn.getReturnType().toString().equals(owner.toString()) && fn.getParameters().size()==3
                                &&fn.getParameters().stream().allMatch(a->a.asType().getKind()==TypeKind.DOUBLE)
                                &&offset.getArguments().size()==3&&offset.getTypeArguments().isEmpty()
                                &&offset.getMethodSelect() instanceof MemberSelectTree);
                            var s=(MemberSelectTree)offset.getMethodSelect();
                            for(var x:offset.getArguments()){
                                check(x instanceof LiteralTree lit && lit.getValue() instanceof Number n
                                    &&Set.of(0.0,0.5,1.0).contains(n.doubleValue()));
                                offsets.add(span(x));
                            }
                            instances.add(offset);core=child(child(core,s),s.getExpression());
                        }
                        var f=fn(core); check(isVectorIntegerParameter(f));
                        ExpressionTree actual;
                        if(legacy) {
                            check(core.getLeaf() instanceof NewClassTree);
                            var ctor=(NewClassTree)core.getLeaf();
                            check(methodShape(f,"<init>",false)&&ctor.getArguments().size()==1
                                &&ctor.getClassBody()==null&&ctor.getTypeArguments().isEmpty() && ctor.getEnclosingExpression()==null);
                            var id=ctor.getIdentifier();check(owner.equals(sym(child(core,id))));
                            check(Set.of(OLD,"Vec3d").contains(span(id)));types.add(id);
                            actual=ctor.getArguments().get(0);
                        } else {
                            check(methodShape(f,"copy",true)&&f.getReturnType().toString().equals(owner.toString())
                                &&core.getLeaf() instanceof MethodInvocationTree);
                            var call=(MethodInvocationTree)core.getLeaf();
                            check(call.getArguments().size()==1&&call.getTypeArguments().isEmpty()
                                &&call.getMethodSelect() instanceof MemberSelectTree);
                            var sel=(MemberSelectTree)call.getMethodSelect();var q=sel.getExpression();
                            check(span(q).equals(NEW)&&owner.equals(sym(child(child(core,sel),q))));types.add(q);
                            actual=call.getArguments().get(0);
                        }
                        // Reading one existing local/parameter before invokestatic has no user-visible evaluation.
                        // Leave fields, calls, null casts and other evaluated arguments out of this admission.
                        var arg=child(core,actual);var s=sym(arg);
                        check(actual instanceof IdentifierTree && s!=null &&
                            Set.of(ElementKind.LOCAL_VARIABLE,ElementKind.PARAMETER).contains(s.getKind()) &&
                            s.asType().toString().equals("net.minecraft.util.math.BlockPos"));
                        instances.add(core.getLeaf());
                        sites.add("position:"+span(actual)+":"+String.join(",",offsets));
                        edit(t.getInitializer(),NEW+".copy("+span(actual)+")"+
                             (offsets.isEmpty()?"":".add("+String.join(", ",offsets)+")"));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(instances.contains(t))return super.visitMethodInvocation(t,v);
                    check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());
                    if(owner.equals(e.getEnclosingElement()))check(instances.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=fn(getCurrentPath());
                    surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
                void verify(Tree t){
                    var element=sym(getCurrentPath());
                    if(owner.equals(element))check(types.contains(t));
                    if(vectors.containsKey(element))check(refs.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&owner.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.FIELD){
                        check(Set.of("x","y","z").contains(e.getSimpleName().toString())&&e.asType().getKind()==TypeKind.DOUBLE
                            &&e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL)));
                        owned(child(p,t.getExpression()));
                        sites.add("axis:"+e.getSimpleName());
                    }
                    verify(t);return super.visitMemberSelect(t,v);
                }
                }.scan(unit,null);

            }
            check(!sites.isEmpty()&&!vectors.isEmpty()&&used.equals(vectors.keySet()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected an exact BlockPos-to-vector copy consumed only through scalar axes");}
}
