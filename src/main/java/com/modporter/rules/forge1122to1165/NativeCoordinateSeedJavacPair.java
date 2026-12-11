package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Keep the original receiver and coordinate evaluation order, including exceptional paths. */
final class NativeCoordinateSeedJavacPair {
    private static final String MATH="net.minecraft.util.math.MathHelper", RANDOM="java.util.Random";
    private static final String PREFIX="__modporterCoord";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(PREFIX));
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
                throw new IllegalArgumentException("Native coordinate seed attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var math=Objects.requireNonNull(task.getElements().getTypeElement(MATH));
            var random=Objects.requireNonNull(task.getElements().getTypeElement(RANDOM));
            check(trees.getPath(math)==null&&trees.getPath(random)==null);
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                String span(Tree t){
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);
                }
                void replace(Tree t,String v){
                    String before=span(t);check(!before.contains("//")&&!before.contains("/*"));
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    edits.add(new Edit(a,a+before.length(),before,v));
                }
                boolean coordinate(ExecutableElement f){
                    return math.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("getCoordinateRandom");
                }
                String call(ExecutableElement e,TreePath p,MethodInvocationTree node){
                    var role=legacy?"net.minecraft.util.math.Vec3i":"net.minecraft.util.math.vector.Vector3i";
                    if(e.getEnclosingElement().toString().equals(role)&&node.getMethodSelect() instanceof MemberSelectTree sel&&
                        Set.of("getX","getY","getZ").contains(e.getSimpleName().toString())&&e.getParameters().isEmpty()&&
                        e.getReturnType().getKind()==TypeKind.INT&&e.getModifiers().contains(Modifier.PUBLIC)&&
                        trees.getTypeMirror(child(child(p,sel),sel.getExpression())).toString().equals("net.minecraft.util.math.BlockPos")){
                        for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                            var leaf=q.getLeaf();
                            if(legacy&&accepted.contains(leaf))return "native-blockpos-coordinate:"+e.getSimpleName();
                            if(!legacy&&leaf instanceof VariableTree v&&Set.of(PREFIX+"X",PREFIX+"Y",PREFIX+"Z").contains(v.getName().toString()))
                                return "native-blockpos-coordinate:"+e.getSimpleName();
                            if(leaf instanceof LambdaExpressionTree||leaf instanceof ClassTree||leaf instanceof MethodTree)break;
                        }
                    }
                    return "call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType();
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
                    var p=getCurrentPath();var e=fn(p);var stmt=p.getParentPath().getLeaf();
                    if(coordinate(e)) check(legacy&&accepted.contains(t));
                    else if(random.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("setSeed")&&
                        t.getArguments().size()==1&&t.getMethodSelect() instanceof MemberSelectTree sel){
                        var a=child(p,t.getArguments().get(0));var r=child(child(p,sel),sel.getExpression());
                        if(legacy&&a.getLeaf() instanceof MethodInvocationTree inner&&coordinate(fn(a))){
                            check(stmt instanceof ExpressionStatementTree&&t.getTypeArguments().isEmpty()&&
                                e.getReturnType().getKind()==TypeKind.VOID&&e.getParameters().size()==1&&
                                e.getParameters().get(0).asType().getKind()==TypeKind.LONG&&
                                e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC));
                            var old=fn(a);
                            check(inner.getMethodSelect() instanceof MemberSelectTree&&inner.getTypeArguments().isEmpty()&&inner.getArguments().size()==3&&
                                old.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&old.getReturnType().getKind()==TypeKind.LONG&&
                                old.getParameters().size()==3&&old.getParameters().stream().allMatch(q->q.asType().getKind()==TypeKind.INT));
                            var s=(MemberSelectTree)inner.getMethodSelect();
                            check(math.equals(sym(child(child(a,s),s.getExpression()))));
                            check(Set.of("MathHelper.getCoordinateRandom",MATH+".getCoordinateRandom").contains(span(s)));
                            accepted.add(inner);
                            var input=inner.getArguments().stream().map(this::span).toList();
                            replace(stmt,"{ final java.util.Random "+PREFIX+"Receiver = "+span(r.getLeaf())+
                                "; final int "+PREFIX+"X = "+input.get(0)+", "+PREFIX+"Y = "+input.get(1)+", "+PREFIX+"Z = "+input.get(2)+
                                "; final long "+PREFIX+"Word = (long)("+PREFIX+"X * 3129871) ^ (long)"+PREFIX+"Z * 116129781L ^ (long)"+PREFIX+"Y; "+
                                PREFIX+"Receiver.setSeed("+PREFIX+"Word * "+PREFIX+"Word * 42317861L + "+PREFIX+"Word * 11L); }");
                            sites.add("native Random.setSeed(long) legacy unshifted");
                        } else if(!legacy&&r.getLeaf() instanceof IdentifierTree id&&id.getName().contentEquals(PREFIX+"Receiver")) {
                            var receiver=sym(r);check(receiver!=null&&receiver.getKind()==ElementKind.LOCAL_VARIABLE&&
                                receiver.asType().toString().equals(RANDOM)&&e.getReturnType().getKind()==TypeKind.VOID&&
                                e.getParameters().size()==1&&e.getParameters().get(0).asType().getKind()==TypeKind.LONG&&
                                stmt instanceof ExpressionStatementTree);
                            sites.add("native Random.setSeed(long) legacy unshifted");
                        } else surrounding.add(call(e,p,t));
                    } else surrounding.add(call(e,p,t));
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!coordinate(e));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+":"+e);return super.visitNewClass(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=fn(getCurrentPath());surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
            }.scan(unit,null);
            check(!sites.isEmpty());return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a closed native coordinate hash feeding an exact Random.setSeed statement");}
}
