package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** A fresh old vector is consumed only by the exact stock block-coordinate floor constructor. */
final class NativeVectorBlockFloorJavacPair {
    static final String OLD="net.minecraft.util.math.Vec3d";
    static final String NEW="net.minecraft.util.math.vector.Vector3d";
    static final String BLOCK="net.minecraft.util.math.BlockPos";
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
                throw new IllegalArgumentException("BlockPos vector floor attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            var block=Objects.requireNonNull(task.getElements().getTypeElement(BLOCK));
            check(trees.getPath(owner)==null&&trees.getPath(block)==null);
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
                    check(expected.equals(OLD)||expected.equals("Vec3d"));
                    edits.add(new Edit(a,b,expected,NEW));
                }
                Tree method(TreePath p){
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        if(q.getLeaf() instanceof MethodTree)return q.getLeaf();
                    }
                    return null;
                }
                void fresh(TreePath p){
                    check(p.getLeaf() instanceof NewClassTree n&&n.getClassBody()==null&&n.getEnclosingExpression()==null&&
                        n.getTypeArguments().isEmpty()&&n.getArguments().size()==3);
                    var n=(NewClassTree)p.getLeaf();
                    var e=sym(p);check(e instanceof ExecutableElement);
                    var ctor=(ExecutableElement)e;
                    check(ctor.getKind()==ElementKind.CONSTRUCTOR&&owner.equals(ctor.getEnclosingElement())&&
                        ctor.getModifiers().contains(Modifier.PUBLIC)&&ctor.getParameters().size()==3&&
                        ctor.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE));
                    nominal(child(p,n.getIdentifier()));allowed.add(n);sites.add("new(DDD)");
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
                        fresh(child(p,t.getInitializer()));
                        locals.put(e,method(p));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitAssignment(AssignmentTree t,Void v){
                    var p=getCurrentPath();var lhs=child(p,t.getVariable());var e=sym(lhs);
                    if(e!=null&&locals.containsKey(e)){
                        check(locals.get(e)==method(p)&&p.getParentPath().getLeaf() instanceof ExpressionStatementTree es&&es.getExpression()==t);
                        allowed.add(lhs.getLeaf());fresh(child(p,t.getExpression()));
                    }
                    return super.visitAssignment(t,v);
                }
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String literal)
                        check(!Set.of("Vec3d", OLD, "Vector3d", NEW).contains(literal));
                    return super.visitLiteral(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    use(getCurrentPath());return super.visitIdentifier(t,v);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    use(getCurrentPath());return super.visitMemberSelect(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);check(e instanceof ExecutableElement);
                    var ctor=(ExecutableElement)e;
                    if(owner.equals(ctor.getEnclosingElement()))check(allowed.contains(t));
                    else if(block.equals(ctor.getEnclosingElement())&&ctor.getParameters().size()==1&&
                        task.getTypes().isSameType(ctor.getParameters().get(0).asType(),owner.asType())){
                        check(ctor.getModifiers().contains(Modifier.PUBLIC)&&t.getArguments().size()==1&&
                            t.getClassBody()==null&&t.getEnclosingExpression()==null&&t.getTypeArguments().isEmpty());
                        var arg=child(p,t.getArguments().get(0));
                        if(arg.getLeaf() instanceof IdentifierTree&&locals.containsKey(sym(arg)))
                            allowed.add(arg.getLeaf());
                        else fresh(arg);
                        sites.add("BlockPos floor from exact native vector");
                    }else surrounding.add("new:"+ctor.getEnclosingElement()+":"+ctor);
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
            check(sites.stream().anyMatch(s->s.equals("BlockPos floor from exact native vector")));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean okay){
        if(!okay)throw new IllegalArgumentException("BlockPos floor does not consume an exact fresh local native vector");
    }
}
