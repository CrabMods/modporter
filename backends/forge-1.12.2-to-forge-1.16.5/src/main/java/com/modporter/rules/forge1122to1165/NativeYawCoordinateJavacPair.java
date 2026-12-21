package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Exact stock yaw over a fresh vector, with only scalar observation of its immutable fields. */
final class NativeYawCoordinateJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3d", NEW="net.minecraft.util.math.vector.Vector3d";
    private static final Set<String> AXES=Set.of("x","y","z");
    private static final Set<TypeKind> NUMBER=EnumSet.of(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,
        TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE);
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var ds=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(ds,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,ds,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse(); task.analyze();
            for(var d:ds.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native yaw coordinate attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var allocations=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var rotations=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var locals=new HashMap<Element,Element>();var observed=new HashSet<Element>();
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var cu:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                boolean vec(TreePath p){return task.getTypes().isSameType(trees.getTypeMirror(p),owner.asType());}
                ExecutableElement exe(TreePath p){var s=sym(p);check(s instanceof ExecutableElement);return (ExecutableElement)s;}
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return sym(q);
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                    }
                    return null;
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(cu,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(cu,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String v){if(legacy)edits.add(new Edit(start(t),end(t),span(t),v));}
                void type(TreePath p){
                    var t=p.getLeaf();
                    check(owner.equals(sym(p))); allowed.add(t);
                    var from=span(t);check(Set.of(legacy?OLD:NEW,legacy?"Vec3d":"Vector3d").contains(from));
                    edit(t,from.equals(OLD)?NEW:"Vector3d");
                }
                TreePath unwrap(TreePath p){while(p.getLeaf() instanceof ParenthesizedTree e)p=child(p,e.getExpression());return p;}
                boolean pure(TreePath p){
                    p=unwrap(p);
                    if(!NUMBER.contains(trees.getTypeMirror(p).getKind()))return false;
                    if(p.getLeaf() instanceof LiteralTree t)return t.getValue() instanceof Number||t.getValue() instanceof Character;
                    if(p.getLeaf() instanceof IdentifierTree){var s=sym(p);return s!=null&&
                        Set.of(ElementKind.LOCAL_VARIABLE,ElementKind.PARAMETER).contains(s.getKind())&&NUMBER.contains(s.asType().getKind());}
                    if(p.getLeaf() instanceof TypeCastTree t)return pure(child(p,t.getExpression()));
                    if(p.getLeaf() instanceof UnaryTree t&&Set.of(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS).contains(t.getKind()))return pure(child(p,t.getExpression()));
                    return false;
                }
                String normalize(String x){return "("+x+" == 0.0D ? 0.0D : "+x+")";}
                String converted(String x){return "((double) ("+x+"))";}
                boolean zero(Tree t){return t instanceof LiteralTree lit&&lit.getValue() instanceof Double&&span(t).equals("0.0D");}

                void constructorArg(TreePath p){
                    var t=p.getLeaf();
                    if(legacy){
                        check(pure(p)); edit(t,normalize(converted(span(t))));
                    }else{
                        var u=unwrap(p);check(u.getLeaf() instanceof ConditionalExpressionTree);
                        var c=(ConditionalExpressionTree)u.getLeaf();
                        var q=unwrap(child(u,c.getCondition()));check(q.getLeaf() instanceof BinaryTree);
                        var b=(BinaryTree)q.getLeaf();
                        check(b.getKind()==Tree.Kind.EQUAL_TO&&zero(b.getRightOperand())&&zero(c.getTrueExpression()));
                        var original=unwrap(child(q,b.getLeftOperand()));
                        check(original.getLeaf() instanceof TypeCastTree&&pure(original));
                        String x=span(b.getLeftOperand());
                        check(x.equals(span(c.getFalseExpression()))&&span(t).equals(normalize(x)));
                    }
                }

                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(sym(p))){check(!t.isStatic());type(p);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&task.getTypes().isSameType(e.asType(),owner.asType())){
                        var enclosing=method(p);
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&p.getParentPath().getLeaf() instanceof BlockTree&&
                            t.getInitializer()!=null&&enclosing!=null&&t.getModifiers().getAnnotations().isEmpty());
                        var q=unwrap(child(p,t.getInitializer()));check(q.getLeaf() instanceof MethodInvocationTree);
                        var call=(MethodInvocationTree)q.getLeaf();var f=exe(q);
                        check(owner.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("rotateYaw")&&
                            f.getParameters().size()==1&&f.getParameters().get(0).asType().getKind()==TypeKind.FLOAT&&
                            task.getTypes().isSameType(f.getReturnType(),owner.asType())&&
                            f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)&&
                            call.getTypeArguments().isEmpty()&&call.getArguments().size()==1&&call.getMethodSelect() instanceof MemberSelectTree);
                        var sel=(MemberSelectTree)call.getMethodSelect();
                        var r=unwrap(child(child(q,sel),sel.getExpression()));check(r.getLeaf() instanceof NewClassTree);
                        var n=(NewClassTree)r.getLeaf();var ctor=exe(r);
                        check(owner.equals(ctor.getEnclosingElement())&&ctor.getModifiers().contains(Modifier.PUBLIC)&&
                            ctor.getParameters().size()==3&&ctor.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE)&&
                            n.getArguments().size()==3&&n.getEnclosingExpression()==null&&n.getClassBody()==null&&n.getTypeArguments().isEmpty());
                        n.getArguments().forEach(a->constructorArg(child(r,a)));
                        type(child(r,n.getIdentifier())); type(child(p,t.getType()));
                        locals.put(e,enclosing);allocations.add(n);rotations.add(call);allowed.add(sel);
                        sites.add("fresh yaw:"+e.getSimpleName());
                    }
                    return super.visitVariable(t,v);
                }

                Element coordinate(TreePath p){
                    check(p.getLeaf() instanceof MemberSelectTree);
                    var t=(MemberSelectTree)p.getLeaf();
                    var f=sym(p);
                    check(f!=null&&f.getKind()==ElementKind.FIELD&&owner.equals(f.getEnclosingElement())&&
                        AXES.contains(f.getSimpleName().toString())&&f.asType().getKind()==TypeKind.DOUBLE&&
                        f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&!f.getModifiers().contains(Modifier.STATIC));
                    var r=unwrap(child(p,t.getExpression()));var local=sym(r);
                    check(r.getLeaf() instanceof IdentifierTree&&locals.containsKey(local)&&locals.get(local).equals(method(p)));
                    allowed.add(t);allowed.add(r.getLeaf());observed.add(local);
                    return local;
                }
                @Override public Void visitConditionalExpression(ConditionalExpressionTree t,Void v){
                    var p=getCurrentPath();var alt=unwrap(child(p,t.getFalseExpression()));
                    if(!legacy&&alt.getLeaf() instanceof MemberSelectTree&&sym(alt)!=null&&owner.equals(sym(alt).getEnclosingElement())){
                        var c=unwrap(child(p,t.getCondition()));check(c.getLeaf() instanceof BinaryTree);
                        var b=(BinaryTree)c.getLeaf();
                        check(b.getKind()==Tree.Kind.EQUAL_TO&&zero(b.getRightOperand())&&zero(t.getTrueExpression()));
                        var first=unwrap(child(c,b.getLeftOperand()));
                        var local=coordinate(alt);
                        check(local.equals(coordinate(first))&&sym(alt).equals(sym(first)));
                        check(span(b.getLeftOperand()).equals(span(t.getFalseExpression())));
                        check(p.getParentPath().getLeaf() instanceof ParenthesizedTree&&
                            span(p.getParentPath().getLeaf()).equals(normalize(span(t.getFalseExpression()))));
                        sites.add("coordinate "+local.getSimpleName()+":"+sym(alt).getSimpleName());
                    }
                    return super.visitConditionalExpression(t,v);
                }

                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var f=exe(getCurrentPath());
                    if(owner.equals(f.getEnclosingElement()))check(rotations.contains(t));
                    else surrounding.add("call:"+f.getEnclosingElement()+":"+f+":"+f.getReturnType()+":"+trees.getTypeMirror(getCurrentPath()));
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var f=exe(getCurrentPath());
                    if(owner.equals(f.getEnclosingElement()))check(allocations.contains(t));
                    else surrounding.add("new:"+f.getEnclosingElement()+":"+f);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var f=exe(getCurrentPath());check(!owner.equals(f.getEnclosingElement()));
                    surrounding.add("reference:"+f.getEnclosingElement()+":"+f);return super.visitMemberReference(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var f=exe(getCurrentPath());surrounding.add("decl:"+f.getEnclosingElement()+":"+f+":"+f.getReturnType());return super.visitMethod(t,v);
                }
                void verify(Tree t){
                    var e=sym(getCurrentPath());
                    if(e!=null&&(owner.equals(e)||owner.equals(e.getEnclosingElement())||locals.containsKey(e)))check(allowed.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(legacy&&e!=null&&e.getKind()==ElementKind.FIELD&&owner.equals(e.getEnclosingElement())){
                        var local=coordinate(p);sites.add("coordinate "+local.getSimpleName()+":"+e.getSimpleName());
                        edit(t,normalize(span(t)));
                    }
                    verify(t);return super.visitMemberSelect(t,v);
                }
            }.scan(cu,null);
            check(!locals.isEmpty()&&observed.equals(locals.keySet()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean valid){if(!valid)throw new IllegalArgumentException("Expected one stock yaw on a fresh vector, pure primitive inputs, and closed coordinate reads");}
}
