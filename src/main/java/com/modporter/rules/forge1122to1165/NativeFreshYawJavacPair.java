package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Fresh finite-coordinate yaw, observed only through primitive axis reads. */
final class NativeFreshYawJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3d", NEW="net.minecraft.util.math.vector.Vector3d";
    private static final double MAX_COORD=65536.0D;
    record Edit(int start,int end,String before,String after) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> external) {}

    static Proof inspect(List<Path> cp,String filename,String source,boolean legacy)throws Exception{
        String nominal=legacy?OLD:NEW;
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var file=NativeRegistryCompilerCompanions.unit(filename,source);
            var javac=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(file));
            var parsed=javac.parse();javac.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Fresh yaw attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(javac);var unit=parsed.iterator().next();
            var owner=Objects.requireNonNull(javac.getElements().getTypeElement(nominal));must(trees.getPath(owner)==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var external=new ArrayList<String>();
            var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var calls=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var reads=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var locals=new HashMap<Element,Element>();var used=new HashSet<Element>();
            var scanner=new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                Element method(TreePath p){
                    for(;p!=null;p=p.getParentPath()){
                        if(p.getLeaf() instanceof MethodTree)return sym(p);
                        if(p.getLeaf() instanceof LambdaExpressionTree||p.getLeaf() instanceof ClassTree)return null;
                    }
                    return null;
                }
                String span(Tree t){int a=start(t),b=(int)trees.getSourcePositions().getEndPosition(unit,t);must(a>=0&&b>a&&b<=source.length());return source.substring(a,b);}
                int start(Tree t){return (int)trees.getSourcePositions().getStartPosition(unit,t);}
                void edit(Tree t,String after){
                    String before=span(t);must(!before.contains("//")&&!before.contains("/*"));
                    if(legacy&&!before.equals(after))edits.add(new Edit(start(t),start(t)+before.length(),before,after));
                }
                void type(TreePath p){
                    String shortName=legacy?"Vec3d":"Vector3d";
                    must(owner.equals(sym(p))&&Set.of(nominal,shortName).contains(span(p.getLeaf())));
                    types.add(p.getLeaf());edit(p.getLeaf(),NEW);
                }
                boolean isCoordOwner(Element e){return e!=null&&owner.equals(e.getEnclosingElement());}
                TreePath bare(TreePath q){
                    while(q.getLeaf() instanceof ParenthesizedTree p)q=child(q,p.getExpression());
                    return q;
                }
                boolean floatCast(TypeCastTree c,TreePath p){
                    String t=trees.getTypeMirror(child(p,c.getType())).toString();
                    return t.equals("float")||t.equals("double");
                }
                double literalBound(TreePath q){
                    q=bare(q);
                    if(q.getLeaf() instanceof LiteralTree l&&l.getValue() instanceof Number n){
                        double abs=Math.abs(n.doubleValue());return Double.isFinite(abs)&&abs<=MAX_COORD?abs:Double.NaN;
                    }
                    if(q.getLeaf() instanceof TypeCastTree c&&floatCast(c,q))
                        return literalBound(child(q,c.getExpression()));
                    if(q.getLeaf() instanceof UnaryTree u&&(u.getKind()==Tree.Kind.UNARY_MINUS||u.getKind()==Tree.Kind.UNARY_PLUS))
                        return literalBound(child(q,u.getExpression()));
                    return Double.NaN;
                }
                double update(TreePath value,Element local){
                    TreePath p=bare(value);var t=p.getLeaf();
                    double constant=literalBound(p);if(Double.isFinite(constant))return constant;
                    if(t instanceof TypeCastTree cast&&floatCast(cast,p))return update(child(p,cast.getExpression()),local);
                    if(t instanceof BinaryTree b&&b.getKind()==Tree.Kind.PLUS){
                        TreePath left=bare(child(p,b.getLeftOperand()));
                        while(left.getLeaf() instanceof TypeCastTree c&&floatCast(c,left))left=bare(child(left,c.getExpression()));
                        if(left.getLeaf() instanceof IdentifierTree&&local.equals(sym(left)))
                            return literalBound(child(p,b.getRightOperand()));
                    }
                    return Double.NaN;
                }
                void bounded(TreePath q,Element caller){
                    q=bare(q);
                    if(Double.isFinite(literalBound(q)))return;
                    while(q.getLeaf() instanceof TypeCastTree cast&&floatCast(cast,q))q=bare(child(q,cast.getExpression()));
                    must(q.getLeaf() instanceof IdentifierTree&&sym(q) instanceof VariableElement);
                    Element v=sym(q);
                    must(v.getKind()==ElementKind.LOCAL_VARIABLE&&caller.equals(v.getEnclosingElement())&&
                        (v.asType().getKind()==TypeKind.FLOAT||v.asType().getKind()==TypeKind.DOUBLE));
                    TreePath declared=Objects.requireNonNull(trees.getPath(v));var decl=(VariableTree)declared.getLeaf();
                    must(decl.getInitializer()!=null);
                    double[] bounds={literalBound(child(declared,decl.getInitializer()))};int[] count={0};
                    must(Double.isFinite(bounds[0]));
                    new TreePathScanner<Void,Void>(){
                        boolean same(Tree syntax){return v.equals(sym(child(getCurrentPath(),syntax)));}
                        @Override public Void visitAssignment(AssignmentTree a,Void x){
                            if(same(a.getVariable())){
                                must(++count[0]<=8);
                                for(var p=getCurrentPath();p!=null&&!(p.getLeaf() instanceof MethodTree);p=p.getParentPath())
                                    must(!Set.of(Tree.Kind.FOR_LOOP,Tree.Kind.ENHANCED_FOR_LOOP,Tree.Kind.WHILE_LOOP,Tree.Kind.DO_WHILE_LOOP,
                                        Tree.Kind.LAMBDA_EXPRESSION,Tree.Kind.CLASS).contains(p.getLeaf().getKind()));
                                bounds[0]+=update(child(getCurrentPath(),a.getExpression()),v)+1.0D;
                                must(bounds[0]<=MAX_COORD);
                            }
                            return super.visitAssignment(a,x);
                        }
                        @Override public Void visitCompoundAssignment(CompoundAssignmentTree a,Void x){must(!same(a.getVariable()));return super.visitCompoundAssignment(a,x);}
                        @Override public Void visitUnary(UnaryTree a,Void x){
                            if(Set.of(Tree.Kind.POSTFIX_DECREMENT,Tree.Kind.PREFIX_DECREMENT,Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.PREFIX_INCREMENT).contains(a.getKind()))
                                must(!same(a.getExpression()));
                            return super.visitUnary(a,x);
                        }
                    }.scan(TreePath.getPath(unit,unit),null);
                }
                TreePath unwrapNormalized(TreePath p,boolean argument){
                    p=bare(p);must(p.getLeaf() instanceof BinaryTree);
                    var bin=(BinaryTree)p.getLeaf();
                    must(bin.getKind()==Tree.Kind.PLUS&&span(bin.getRightOperand()).equals("0.0D"));
                    var x=bare(child(p,bin.getLeftOperand()));
                    if(!argument)return x;
                    must(x.getLeaf() instanceof TypeCastTree cast&&floatCast(cast,x));
                    var cast=(TypeCastTree)x.getLeaf();
                    must(cast.getExpression() instanceof ParenthesizedTree);
                    return child(child(x,cast.getExpression()),((ParenthesizedTree)cast.getExpression()).getExpression());
                }
                @Override public Void visitImport(ImportTree t,Void n){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(sym(p))){must(!t.isStatic());type(p);}
                    return super.visitImport(t,n);
                }
                @Override public Void visitVariable(VariableTree t,Void n){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&e.asType().toString().equals(nominal)){
                        var caller=method(p);must(caller!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE&&
                            t.getInitializer() instanceof MethodInvocationTree&&t.getModifiers().getAnnotations().isEmpty()&&locals.put(e,caller)==null);
                        type(child(p,t.getType()));
                        var call=(MethodInvocationTree)t.getInitializer();var at=child(p,call);var token=sym(at);
                        must(isCoordOwner(token)&&token instanceof ExecutableElement&&call.getMethodSelect() instanceof MemberSelectTree&&
                            call.getArguments().size()==1&&call.getTypeArguments().isEmpty());
                        var component=(ExecutableElement)token;
                        must(component.getSimpleName().contentEquals("rotateYaw")&&component.getParameters().size()==1&&
                            component.getParameters().get(0).asType().getKind()==TypeKind.FLOAT&&component.getReturnType().toString().equals(nominal)&&
                            component.getModifiers().contains(Modifier.PUBLIC)&&!component.getModifiers().contains(Modifier.STATIC));
                        var selector=(MemberSelectTree)call.getMethodSelect();var recv=bare(child(child(at,selector),selector.getExpression()));
                        must(recv.getLeaf() instanceof NewClassTree&&sym(recv) instanceof ExecutableElement);
                        var ctor=(NewClassTree)recv.getLeaf();var init=(ExecutableElement)sym(recv);
                        must(isCoordOwner(init)&&init.getModifiers().contains(Modifier.PUBLIC)&&init.getParameters().size()==3&&
                            init.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE)&&ctor.getArguments().size()==3&&
                            ctor.getEnclosingExpression()==null&&ctor.getClassBody()==null&&ctor.getTypeArguments().isEmpty());
                        type(child(recv,ctor.getIdentifier()));calls.add(call);calls.add(ctor);
                        for(var a:ctor.getArguments()){
                            var ap=child(recv,a);var real=legacy?ap:unwrapNormalized(ap,true);
                            bounded(real,caller);
                            sites.add("coordinate:"+span(real.getLeaf()));
                            if(legacy)edit(a,"(((double)("+span(a)+")) + 0.0D)");
                        }
                        sites.add("rotation:"+span(call.getArguments().get(0)));
                    }
                    return super.visitVariable(t,n);
                }
                void bindings(Element e,String what){
                    if(e instanceof ExecutableElement f)external.add(what+":"+f.getEnclosingElement()+":"+f+":"+f.getReturnType());
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void n){
                    var e=sym(getCurrentPath());if(isCoordOwner(e))must(calls.contains(t));else bindings(e,"call");
                    return super.visitMethodInvocation(t,n);
                }
                @Override public Void visitNewClass(NewClassTree t,Void n){
                    var e=sym(getCurrentPath());if(isCoordOwner(e))must(calls.contains(t));else bindings(e,"new");
                    return super.visitNewClass(t,n);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void n){
                    var e=sym(getCurrentPath());must(!isCoordOwner(e));bindings(e,"reference");return super.visitMemberReference(t,n);
                }
                @Override public Void visitMethod(MethodTree t,Void n){bindings(sym(getCurrentPath()),"declaration");return super.visitMethod(t,n);}
                void verify(Tree t){
                    var e=sym(getCurrentPath());if(owner.equals(e))must(types.contains(t));if(locals.containsKey(e))must(reads.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void n){verify(t);return super.visitIdentifier(t,n);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void n){
                    var p=getCurrentPath();var e=sym(p);
                    if(isCoordOwner(e)&&e.getKind()==ElementKind.FIELD){
                        var q=bare(child(p,t.getExpression()));var variable=sym(q);var current=method(p);
                        must(Set.of("x","y","z").contains(t.getIdentifier().toString())&&e.asType().getKind()==TypeKind.DOUBLE&&
                            e.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&q.getLeaf() instanceof IdentifierTree&&
                            current!=null&&current.equals(locals.get(variable)));
                        reads.add(q.getLeaf());used.add(variable);sites.add("axis:"+t.getIdentifier());
                        if(legacy)edit(t,"("+span(t)+" + 0.0D)");
                        else must(unwrapNormalized(p.getParentPath(),false).getLeaf()==t);
                    }
                    verify(t);return super.visitMemberSelect(t,n);
                }
            };
            scanner.scan(unit,null);
            must(!locals.isEmpty()&&used.equals(locals.keySet()));
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(external));
        }
    }

    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void must(boolean v){if(!v)throw new IllegalArgumentException("Fresh yaw requires finite bounded coordinates and a nonescaping stock vector");}
}
