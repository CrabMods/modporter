package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed two-dimensional sampler use with statically bounded finite coordinates. */
final class NativeBoundedSimplex2dJavacPair {
    static final String OLD="net.minecraft.world.gen.NoiseGeneratorSimplex";
    static final String NEW="com.modporter.compat.forge1122.noise.LegacySimplex2D";
    private static final double LIMIT=2147483648.0;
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
                throw new IllegalArgumentException("Native bounded simplex attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var created=new HashMap<Element,Element>();var uses=new HashSet<Element>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);check(top.getKind()==Tree.Kind.CLASS);
                var author=trees.getElement(TreePath.getPath(unit,top));
                new TreePathScanner<Void,Void>(){
                    Element sym(TreePath p){return trees.getElement(p);}
                    ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    TreePath peel(TreePath p){
                        while(p.getLeaf() instanceof ParenthesizedTree q)p=child(p,q.getExpression());
                        return p;
                    }
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return sym(q);
                            if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        }
                        return null;
                    }
                    void typeUse(TreePath p){
                        check(owner.equals(sym(p)));
                        var t=p.getLeaf();var from=span(t);
                        check(Set.of(owner.toString(),owner.getSimpleName().toString()).contains(from));
                        allowed.add(t);
                        if(legacy)edits.add(new Edit(start(t),end(t),from,NEW));
                    }
                    void constructor(TreePath p){
                        check(p.getLeaf() instanceof NewClassTree);
                        var c=(NewClassTree)p.getLeaf();var e=fn(p);
                        check(owner.equals(e.getEnclosingElement())&&e.getModifiers().contains(Modifier.PUBLIC)
                            &&c.getClassBody()==null&&c.getEnclosingExpression()==null&&c.getTypeArguments().isEmpty()
                            &&e.getParameters().size()==1&&e.getParameters().get(0).asType().toString().equals("java.util.Random")
                            &&c.getArguments().size()==1);
                        typeUse(child(p,c.getIdentifier()));allowed.add(c);
                        sites.add("rng:"+span(c.getArguments().get(0)));
                    }
                    double literal(TreePath p){
                        p=peel(p);
                        if(p.getLeaf() instanceof LiteralTree l&&l.getValue() instanceof Number n)return n.doubleValue();
                        if(p.getLeaf() instanceof UnaryTree u&&Set.of(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS).contains(u.getKind())){
                            var v=literal(child(p,u.getExpression()));
                            return u.getKind()==Tree.Kind.UNARY_MINUS?-v:v;
                        }
                        return Double.NaN;
                    }
                    double bounded(TreePath p){
                        p=peel(p);var t=p.getLeaf();var tm=trees.getTypeMirror(p);if(tm==null)return Double.POSITIVE_INFINITY;
                        String k=tm.toString();
                        if(Set.of("byte","short","char","int").contains(k))return LIMIT;
                        double numeric=literal(p);
                        if(Double.isFinite(numeric))return Math.abs(numeric);
                        if(t instanceof BinaryTree binary){
                            var left=child(p,binary.getLeftOperand());
                            var right=child(p,binary.getRightOperand());
                            if(t.getKind()==Tree.Kind.REMAINDER&&k.equals("long")){
                                var divisor=literal(right);
                                if(Double.isFinite(divisor)&&divisor!=0)return Math.abs(divisor);
                            }
                            if(t.getKind()==Tree.Kind.DIVIDE&&k.equals("double")){
                                var divisor=literal(right);
                                if(Double.isFinite(divisor)&&Math.abs(divisor)>=1)return bounded(left)/Math.abs(divisor);
                            }
                        }
                        return Double.POSITIVE_INFINITY;
                    }
                    void useReceiver(TreePath p){
                        p=peel(p);var t=p.getLeaf();
                        if(t instanceof NewClassTree){constructor(p);return;}
                        var value=sym(p);var m=method(p);
                        check(m!=null&&author.equals(m.getEnclosingElement())&&value!=null&&created.containsKey(value));
                        if(value.getKind()==ElementKind.FIELD){
                            if(t instanceof MemberSelectTree s) {
                                var q=child(p,s.getExpression());
                                check(s.getExpression() instanceof IdentifierTree &&
                                    (span(s.getExpression()).equals("this")||author.equals(sym(q))));
                            } else check(t instanceof IdentifierTree);
                        }else check(t instanceof IdentifierTree&&m.equals(created.get(value)));
                        allowed.add(t);uses.add(value);
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                        if(owner.equals(sym(p))){check(!t.isStatic());typeUse(p);}
                        else check(!p.getLeaf().toString().startsWith(owner+"."));
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=sym(p);
                        if(e!=null&&e.asType().toString().equals(owner.toString())){
                            check(t.getInitializer()!=null&&t.getModifiers().getAnnotations().isEmpty());
                            var m=method(p);
                            if(e.getKind()==ElementKind.FIELD)
                                check(author.equals(e.getEnclosingElement())&&e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.FINAL)));
                            else check(e.getKind()==ElementKind.LOCAL_VARIABLE&&m!=null&&author.equals(m.getEnclosingElement())
                                &&p.getParentPath().getLeaf() instanceof BlockTree);
                            typeUse(child(p,t.getType()));constructor(child(p,t.getInitializer()));
                            created.put(e,e.getKind()==ElementKind.FIELD?author:m);
                        }
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);
                        var declaring=e.getEnclosingElement().toString();var name=e.getSimpleName().toString();
                        check(!(declaring.equals("java.lang.Class")&&Set.of("forName","getField","getFields","getDeclaredField",
                          "getDeclaredFields","getMethod","getDeclaredMethod","getDeclaredMethods").contains(name))
                           && !(declaring.equals("java.lang.invoke.MethodHandles.Lookup")
                                 &&(name.startsWith("find")||name.startsWith("unreflect"))));
                        if(owner.equals(e.getEnclosingElement())){
                            var m=method(p);
                            check(m!=null&&author.equals(m.getEnclosingElement())&&e.getSimpleName().contentEquals("getValue")
                                &&e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)
                                &&e.getReturnType().toString().equals("double")&&e.getParameters().size()==2
                                &&e.getParameters().stream().allMatch(z->z.asType().toString().equals("double"))
                                &&t.getArguments().size()==2&&t.getTypeArguments().isEmpty()&&t.getMethodSelect() instanceof MemberSelectTree);
                            var s=(MemberSelectTree)t.getMethodSelect();useReceiver(child(child(p,s),s.getExpression()));
                            for(var x:t.getArguments()){
                                check(bounded(child(p,x))<=LIMIT);
                                sites.add("finite:"+span(x));
                            }
                            allowed.add(s);
                        }else surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=fn(getCurrentPath());
                        if(owner.equals(e.getEnclosingElement()))check(allowed.contains(t));
                        else surrounding.add("new:"+e.getEnclosingElement()+"#"+e);
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var e=fn(getCurrentPath());check(!e.getReturnType().toString().equals(owner.toString()));
                        surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                        surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitLiteral(LiteralTree t,Void v){
                        if(t.getValue() instanceof String value)
                            check(!Set.of(OLD,NEW,"NoiseGeneratorSimplex","LegacySimplex2D").contains(value));
                        return super.visitLiteral(t,v);
                    }
                    void verify(Tree t){
                        var e=sym(getCurrentPath());
                        if(e!=null&&(owner.equals(e)||owner.equals(e.getEnclosingElement())||
                            e instanceof VariableElement q&&q.asType().toString().equals(owner.toString())))
                            check(allowed.contains(t));
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){verify(t);return super.visitMemberSelect(t,v);}
                }.scan(unit,null);
            }
            check(sites.stream().anyMatch(x->x.startsWith("finite:"))&&uses.equals(created.keySet()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean ok){if(!ok)throw new IllegalArgumentException("Expected an owned exact 2-D simplex sampler with bounded finite coordinates");}
}
