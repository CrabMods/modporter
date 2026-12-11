package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Exact Java 8 nominal attribution for two constructor coordinates consumed as primitive fields. */
final class NativeVec2ScalarJavacPair {
    static final String OLD="net.minecraft.util.math.Vec2f";
    static final String NEW="net.minecraft.util.math.vector.Vector2f";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Vec2 coordinate attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var locals=new IdentityHashMap<Element,Tree>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                Element sym(TreePath p){return trees.getElement(p);}
                void nominal(TreePath p){
                    var n=p.getLeaf();check(owner.equals(sym(p)));allowed.add(n);
                    if(!legacy)return;
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,n));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,n));
                    check(a>=0&&b>a&&b<=raw.length());
                    String expected=raw.substring(a,b);
                    check(expected.equals(OLD)||expected.equals("Vec2f"));
                    edits.add(new Edit(a,b,expected,NEW));
                }
                Tree method(TreePath p){
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        if(q.getLeaf() instanceof MethodTree)return q.getLeaf();
                    }
                    return null;
                }
                void freshOrNull(TreePath p){
                    if(p.getLeaf().getKind()==Tree.Kind.NULL_LITERAL){sites.add("null");return;}
                    check(p.getLeaf() instanceof NewClassTree n&&n.getClassBody()==null&&n.getEnclosingExpression()==null&&
                        n.getTypeArguments().isEmpty()&&n.getArguments().size()==2);
                    var n=(NewClassTree)p.getLeaf();
                    var e=sym(p);check(e instanceof ExecutableElement);
                    var ctor=(ExecutableElement)e;
                    check(ctor.getKind()==ElementKind.CONSTRUCTOR&&owner.equals(ctor.getEnclosingElement())&&
                        ctor.getModifiers().contains(Modifier.PUBLIC)&&ctor.getParameters().size()==2&&
                        ctor.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.FLOAT));
                    nominal(child(p,n.getIdentifier()));allowed.add(n);sites.add("new(FF)");
                }
                void use(TreePath p){
                    var t=p.getLeaf();var e=sym(p);
                    if(owner.equals(e))check(allowed.contains(t));
                    if(e!=null&&locals.containsKey(e))check(locals.get(e)==method(p)&&allowed.contains(t));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(sym(p))){check(!t.isStatic());nominal(p);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&task.getTypes().isSameType(e.asType(),owner.asType())){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&t.getInitializer()!=null);
                        nominal(child(p,t.getType()));
                        freshOrNull(child(p,t.getInitializer()));
                        locals.put(e,method(p));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitAssignment(AssignmentTree t,Void v){
                    var p=getCurrentPath();var lhs=child(p,t.getVariable());var e=sym(lhs);
                    if(e!=null&&locals.containsKey(e)){
                        check(locals.get(e)==method(p)&&p.getParentPath().getLeaf() instanceof ExpressionStatementTree es&&es.getExpression()==t);
                        allowed.add(lhs.getLeaf());freshOrNull(child(p,t.getExpression()));
                    }
                    return super.visitAssignment(t,v);
                }
                @Override public Void visitBinary(BinaryTree t,Void v){
                    if(t.getKind()==Tree.Kind.EQUAL_TO||t.getKind()==Tree.Kind.NOT_EQUAL_TO){
                        var p=getCurrentPath();
                        var a=t.getLeftOperand();var b=t.getRightOperand();
                        var ref=a.getKind()==Tree.Kind.NULL_LITERAL?b:b.getKind()==Tree.Kind.NULL_LITERAL?a:null;
                        if(ref!=null&&locals.containsKey(sym(child(p,ref)))){
                            check(ref instanceof IdentifierTree);allowed.add(ref);sites.add("null-check:"+t.getKind());
                        }
                    }
                    return super.visitBinary(t,v);
                }
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String literal)
                        check(!Set.of("Vec2f", OLD, "Vector2f", NEW).contains(literal));
                    return super.visitLiteral(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    use(getCurrentPath());return super.visitIdentifier(t,v);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&owner.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.FIELD){
                        check(Set.of("x","y").contains(e.getSimpleName().toString())&&e.asType().getKind()==TypeKind.FLOAT&&
                            e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&!e.getModifiers().contains(Modifier.STATIC));
                        var ref=child(p,t.getExpression());
                        if(ref.getLeaf() instanceof IdentifierTree&&locals.containsKey(sym(ref)))allowed.add(ref.getLeaf());
                        else {check(ref.getLeaf() instanceof NewClassTree);freshOrNull(ref);}
                        sites.add("read:"+e.getSimpleName());
                    }
                    use(p);return super.visitMemberSelect(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null);
                    if(owner.equals(e.getEnclosingElement()))check(allowed.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null&&!owner.equals(e.getEnclosingElement()));
                    surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null&&!owner.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMemberReference(t,v);
                }
            }.scan(unit,null);
            check(sites.stream().anyMatch(s->s.startsWith("read:")));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean okay){
        if(!okay)throw new IllegalArgumentException("Vec2 position is not an exact fresh local and primitive coordinate consumer");
    }
}
