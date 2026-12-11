package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Exact local vector allocation and scalar consumption without arbitrary virtual value ownership. */
final class NativeClosedVectorDistanceJavacPair {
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
                throw new IllegalArgumentException("Native closed vector distance attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var integerOwner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?
                "net.minecraft.util.math.Vec3i":"net.minecraft.util.math.vector.Vector3i"));
            var blockPos=Objects.requireNonNull(task.getElements().getTypeElement("net.minecraft.util.math.BlockPos"));
            check(trees.getPath(integerOwner)==null&&trees.getPath(blockPos)==null&&
                task.getTypes().isSubtype(blockPos.asType(),integerOwner.asType()));
            var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var instances=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var refs=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var vectors=new HashMap<Element,Element>();
            var used=new HashSet<Element>();
            var rotating=new IdentityHashMap<MethodInvocationTree,Element>();
            var consumed=new HashSet<Element>();
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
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
                TreePath unwrap(TreePath p){
                    while(p.getLeaf() instanceof ParenthesizedTree t)p=child(p,t.getExpression());
                    return p;
                }
                void newVector(TreePath p){
                    p=unwrap(p);check(p.getLeaf() instanceof NewClassTree);
                    var n=(NewClassTree)p.getLeaf();var c=fn(p);
                    check(n.getEnclosingExpression()==null&&n.getClassBody()==null&&n.getTypeArguments().isEmpty()&&
                        owner.equals(c.getEnclosingElement())&&c.getParameters().size()==3&&n.getArguments().size()==3&&
                        c.getModifiers().contains(Modifier.PUBLIC)&&c.getParameters().stream().allMatch(a->a.asType().getKind()==TypeKind.DOUBLE));
                    if(instances.add(n))type(child(p,n.getIdentifier()));
                }
                Element owned(TreePath p){
                    p=unwrap(p);var t=p.getLeaf();var outer=method(p);
                    check(outer!=null);
                    if(t instanceof NewClassTree){newVector(p);return null;}
                    var x=sym(p);check(t instanceof IdentifierTree&&outer.equals(vectors.get(x)));
                    refs.add(t);used.add(x);return x;
                }
                TreePath receiver(TreePath p,MethodInvocationTree t){
                    check(t.getTypeArguments().isEmpty()&&t.getMethodSelect() instanceof MemberSelectTree);
                    var sel=(MemberSelectTree)t.getMethodSelect();
                    return child(child(p,sel),sel.getExpression());
                }
                void member(ExecutableElement e){
                    check(e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(sym(p))){check(!t.isStatic());type(p);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&e.asType().toString().equals(owner.toString())){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&p.getParentPath().getLeaf() instanceof BlockTree&&
                            t.getInitializer()!=null&&method(p)!=null&&t.getModifiers().getAnnotations().isEmpty());
                        var q=unwrap(child(p,t.getInitializer()));
                        if(q.getLeaf() instanceof NewClassTree){newVector(q);}
                        else if(q.getLeaf() instanceof MethodInvocationTree call){
                            var rotation=fn(q);member(rotation);
                            check(owner.equals(rotation.getEnclosingElement())&&rotation.getSimpleName().contentEquals("rotateYaw")&&
                                rotation.getReturnType().toString().equals(owner.toString())&&rotation.getParameters().size()==1&&
                                rotation.getParameters().get(0).asType().getKind()==TypeKind.FLOAT&&call.getArguments().size()==1);
                            // Restrict the permitted intermediate to one rotation from a direct constructor/local.
                            var from=owned(receiver(q,call));
                            check(from==null||!rotating.containsValue(from));
                            rotating.put(call,e);
                        } else check(false);
                        vectors.put(e,method(p));
                        type(child(p,t.getType()));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(owner.equals(e.getEnclosingElement())){
                        member(e);
                        if(rotating.containsKey(t)){
                            sites.add("rotateYaw(float)");
                        }else{
                            var name=e.getSimpleName().toString();
                            check(Set.of("distanceTo","squareDistanceTo").contains(name)&&e.getReturnType().getKind()==TypeKind.DOUBLE);
                            var from=owned(receiver(p,t));if(from!=null)consumed.add(from);
                            if(t.getArguments().size()==1&&e.getParameters().size()==1&&
                                e.getParameters().get(0).asType().toString().equals(owner.toString())){
                                var other=owned(child(p,t.getArguments().get(0)));if(other!=null)consumed.add(other);
                                sites.add(name+"(native vector)");
                            } else {
                                check(name.equals("squareDistanceTo")&&t.getArguments().size()==3&&
                                    e.getParameters().size()==3&&e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE));
                                sites.add(name+"(double,double,double)");
                            }
                        }
                    }else if(integerOwner.equals(e.getEnclosingElement())&&
                        Set.of("getX","getY","getZ").contains(e.getSimpleName().toString())&&
                        e.getParameters().isEmpty()&&e.getReturnType().getKind()==TypeKind.INT&&
                        t.getMethodSelect() instanceof MemberSelectTree&&
                        task.getTypes().isSameType(trees.getTypeMirror(receiver(p,t)),blockPos.asType())){
                        member(e);
                        // This unchanged virtual integer descriptor moved with BlockPos's native base class.
                        // Only compare the nominal slot; never rewrite its receiver or getter expression.
                        surrounding.add("block-position-coordinate:"+e.getSimpleName()+":()I");
                    }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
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
                    var e=fn(getCurrentPath());surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
                void verify(Tree t){
                    var element=sym(getCurrentPath());
                    if(owner.equals(element))check(types.contains(t));
                    if(vectors.containsKey(element))check(refs.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){verify(t);return super.visitMemberSelect(t,v);}
            }.scan(unit,null);
            check(sites.stream().anyMatch(s->!s.equals("rotateYaw(float)"))&&used.equals(vectors.keySet())&&consumed.containsAll(rotating.values()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected fresh nonescaping native vector distance operands and optional single native yaw rotation");}
}
