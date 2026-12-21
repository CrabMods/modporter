package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Exact old getDistance(III)D on a proven stock BlockPos, including the signed int wrap. */
final class NativeWrappedBlockDistanceJavacPair {
    private static final String POS="net.minecraft.util.math.BlockPos";
    private static final String OLD="net.minecraft.util.math.Vec3i", NEW="net.minecraft.util.math.vector.Vector3i";
    private static final String HELPER="modporter$legacyWrappedBlockDistance";
    private static final String BODY="private static double "+HELPER+"("+POS+" pos, int x, int y, int z) {\n"
        +"        double dx = pos.getX() - x, dy = pos.getY() - y, dz = pos.getZ() - z;\n"
        +"        return java.lang.Math.sqrt(dx * dx + dy * dy + dz * dz);\n"
        +"    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy || !raw.contains(HELPER));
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
                throw new IllegalArgumentException("Native wrapped block distance attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var actual=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            var block=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            check(trees.getPath(actual)==null&&trees.getPath(block)==null);
            var removed = legacy ? actual.getEnclosedElements().stream()
                .filter(ExecutableElement.class::isInstance).map(ExecutableElement.class::cast)
                .filter(e->e.getSimpleName().contentEquals("getDistance")&&e.getParameters().size()==3
                    &&e.getParameters().stream().allMatch(t->t.asType().getKind()==TypeKind.INT)
                    &&e.getReturnType().getKind()==TypeKind.DOUBLE)
                .findFirst().orElseThrow() : null;
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);
                check(top.getKind()==Tree.Kind.CLASS);
                var author=trees.getElement(TreePath.getPath(unit,top));
                var writes=new HashSet<Element>();
                new TreePathScanner<Void,Void>(){
                    void written(ExpressionTree x){writes.add(trees.getElement(child(getCurrentPath(),x)));}
                    @Override public Void visitAssignment(AssignmentTree x,Void v){written(x.getVariable());return super.visitAssignment(x,v);}
                    @Override public Void visitCompoundAssignment(CompoundAssignmentTree x,Void v){written(x.getVariable());return super.visitCompoundAssignment(x,v);}
                    @Override public Void visitUnary(UnaryTree x,Void v){
                        if(Set.of(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.PREFIX_DECREMENT,
                             Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.POSTFIX_DECREMENT).contains(x.getKind()))written(x.getExpression());
                        return super.visitUnary(x,v);
                    }
                }.scan(unit,null);
                boolean[] helper={false};
                new TreePathScanner<Void,Void>(){
                    Element symbol(TreePath p){return trees.getElement(p);}
                    ExecutableElement fn(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return symbol(q);
                            if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                        }
                        return null;
                    }
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    boolean fresh(TreePath p){
                        if(!(p.getLeaf() instanceof NewClassTree t))return false;
                        var e=fn(p);
                        return block.equals(e.getEnclosingElement()) && e.getModifiers().contains(Modifier.PUBLIC)
                            &&t.getClassBody()==null&&t.getTypeArguments().isEmpty()&&t.getEnclosingExpression()==null
                            &&e.getParameters().size()==3&&
                            (e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.INT)
                             || e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE));
                    }
                    void receiver(TreePath p){
                        while(p.getLeaf() instanceof ParenthesizedTree x)p=child(p,x.getExpression());
                        if(fresh(p))return;
                        var e=symbol(p);
                        check(p.getLeaf() instanceof IdentifierTree&&e!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE
                            &&!writes.contains(e)&&e.asType().toString().equals(POS));
                        var decl=trees.getPath(e);
                        check(decl!=null&&decl.getLeaf() instanceof VariableTree d && d.getInitializer()!=null
                            &&method(p)!=null&&method(p).equals(method(decl))&&fresh(child(decl,d.getInitializer())));
                    }
                    String stable(ExecutableElement e){
                        String name=e.getEnclosingElement().toString();
                        if(actual.equals(e.getEnclosingElement())&&Set.of("getX","getY","getZ").contains(e.getSimpleName().toString())
                             &&e.getParameters().isEmpty()&&e.getReturnType().getKind()==TypeKind.INT)name="native XYZ getter";
                        return name+":"+e+":"+e.getReturnType();
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);
                        if((legacy&&actual.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("getDistance"))
                             || (!legacy&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER))){
                            var own=method(p); check(own!=null&&author.equals(own.getEnclosingElement()));
                            check(t.getTypeArguments().isEmpty()&&e.getReturnType().getKind()==TypeKind.DOUBLE);
                            var a=t.getArguments();
                            TreePath r; List<? extends ExpressionTree> inputs;
                            if(legacy){
                                check(e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)
                                    &&e.getParameters().size()==3&&e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.INT)
                                    &&a.size()==3&&t.getMethodSelect() instanceof MemberSelectTree);
                                var s=(MemberSelectTree)t.getMethodSelect();
                                r=child(child(p,s),s.getExpression());inputs=a;
                            }else{
                                check(e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&a.size()==4
                                    &&t.getMethodSelect() instanceof IdentifierTree);
                                r=child(p,a.get(0));inputs=a.subList(1,4);
                            }
                            receiver(r);
                            var parts=new ArrayList<String>();parts.add(span(r.getLeaf()));
                            for(var x:inputs)parts.add(span(x));
                            sites.add(String.join(";",parts));
                            if(legacy){
                                var old=span(t);check(!old.contains("/*")&&!old.contains("//"));
                                edits.add(new Edit(start(t),end(t),old,HELPER+"("+String.join(", ",parts)+")"));
                            }
                        }else surrounding.add("call:"+stable(e)+":"+trees.getTypeMirror(p));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        surrounding.add("new:"+stable(fn(getCurrentPath())));
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=fn(getCurrentPath());
                        check(!actual.equals(e.getEnclosingElement())||!e.getSimpleName().contentEquals("getDistance"));
                        surrounding.add("ref:"+stable(e));
                        return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);
                        if(legacy&&e.getSimpleName().contentEquals("getDistance")&&e.getEnclosingElement() instanceof TypeElement declaration)
                            check(!task.getElements().overrides(e,removed,declaration));
                        if(!legacy&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)){
                            check(!helper[0]&&span(t).equals(BODY));helper[0]=true;
                            var seen=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitMethodInvocation(MethodInvocationTree x,Void k){
                                    seen.add(stable(fn(getCurrentPath())));
                                    return super.visitMethodInvocation(x,k);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(seen.equals(List.of("native XYZ getter:getX():int","native XYZ getter:getY():int",
                                "native XYZ getter:getZ():int","java.lang.Math:sqrt(double):double")));
                            return null;
                        }
                        surrounding.add("decl:"+stable(e));
                        return super.visitMethod(t,v);
                    }
                }.scan(unit,null);
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
                }else check(helper[0]);
            }
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected native getDistance on an exact fresh stock BlockPos");}
}
