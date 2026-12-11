package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Legacy open-face point membership, retaining the unusual legacy unordered NaN branch behavior. */
final class NativeLegacyAabbPointJavacPair {
    static final String BOX="net.minecraft.util.math.AxisAlignedBB", OLD_VECTOR="net.minecraft.util.math.Vec3d";
    private static final List<String> FIELDS=List.of("minX","maxX","minY","maxY","minZ","maxZ");
    private static final Set<TypeKind> NUMERIC=Set.of(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE);
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception{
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
            for(var diagnostic:diagnostics.getDiagnostics())if(diagnostic.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("legacy AABB point source attribution failed: "+diagnostic.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var box=Objects.requireNonNull(task.getElements().getTypeElement(BOX));
            var vector=legacy?Objects.requireNonNull(task.getElements().getTypeElement(OLD_VECTOR)):null;
            check(trees.getPath(box)==null&&(!legacy||trees.getPath(vector)==null));
            var fields=new ArrayList<Element>();
            for(var n:FIELDS){
                var candidates=box.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.FIELD&&e.getSimpleName().contentEquals(n)).toList();
                check(candidates.size()==1);
                var field=candidates.get(0);
                check(field.asType().getKind()==TypeKind.DOUBLE&&field.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&
                    !field.getModifiers().contains(Modifier.STATIC));
                fields.add(field);
            }
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var owned=new IdentityHashMap<Element,MethodTree>();
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element symbol(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                MethodTree method(TreePath p){
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        var t=q.getLeaf();
                        if(t instanceof ClassTree||t instanceof LambdaExpressionTree)return null;
                        if(t instanceof MethodTree m)return m.getReturnType()!=null?m:null;
                    }
                    return null;
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void replace(Tree t,String after){
                    String before=span(t);check(!before.contains("//")&&!before.contains("/*"));
                    edits.add(new Edit(start(t),end(t),before,after));
                }
                void exactCtor(TreePath p,Element owner,int count){
                    var t=as(p,NewClassTree.class);var e=fn(p);
                    check(owner.equals(e.getEnclosingElement())&&owner.equals(symbol(child(p,t.getIdentifier())))&&
                        t.getEnclosingExpression()==null&&t.getClassBody()==null&&t.getTypeArguments().isEmpty()&&
                        t.getArguments().size()==count&&e.getParameters().size()==count&&e.getModifiers().contains(Modifier.PUBLIC)&&
                        e.getParameters().stream().allMatch(q->q.asType().getKind()==TypeKind.DOUBLE));
                }
                Element exactBox(TreePath p){
                    var e=symbol(p);
                    check(p.getLeaf() instanceof IdentifierTree&&e!=null&&owned.get(e)==method(p)&&method(p)!=null);
                    accepted.add(p.getLeaf());return e;
                }
                void primitiveRead(TreePath p){
                    var q=unparen(p);check(NUMERIC.contains(trees.getTypeMirror(q).getKind()));
                    if(q.getLeaf() instanceof LiteralTree l){check(l.getValue() instanceof Number||l.getValue() instanceof Character);return;}
                    if(q.getLeaf() instanceof UnaryTree u&&Set.of(Tree.Kind.UNARY_PLUS,Tree.Kind.UNARY_MINUS).contains(u.getKind())){
                        primitiveRead(child(q,u.getExpression()));return;
                    }
                    var v=symbol(q);check(q.getLeaf() instanceof IdentifierTree&&v instanceof VariableElement&&
                        Set.of(ElementKind.LOCAL_VARIABLE,ElementKind.PARAMETER).contains(v.getKind())&&
                        v.getEnclosingElement().equals(symbol(enclosingPath(q)))&&method(q)!=null);
                }
                TreePath enclosingPath(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath())if(q.getLeaf()==method(p)&&q.getLeaf()!=null)return q;
                    throw reject();
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());var rawName=p.getLeaf().toString();
                    if(legacy&&rawName.equals(OLD_VECTOR)){
                        check(!t.isStatic()&&vector.equals(symbol(p)));accepted.add(p.getLeaf());replace(t,"");
                    }else check(!rawName.startsWith(OLD_VECTOR+"."));
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    if(e!=null&&e.asType().toString().equals(BOX)&&e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&
                        t.getInitializer() instanceof NewClassTree) {
                        var init=child(p,t.getInitializer());
                        if(fn(init).getEnclosingElement().equals(box)){
                            exactCtor(init,box,6);owned.put(e,method(p));
                        }
                    }
                    return super.visitVariable(t,v);
                }
                void fromContains(TreePath p){
                    var c=as(p,MethodInvocationTree.class);var e=fn(p);
                    check(c.getTypeArguments().isEmpty()&&c.getArguments().size()==1&&e.getParameters().size()==1&&
                        legacy&&e.getParameters().get(0).asType().toString().equals(OLD_VECTOR)&&
                        e.getReturnType().getKind()==TypeKind.BOOLEAN&&e.getModifiers().contains(Modifier.PUBLIC)&&
                        !e.getModifiers().contains(Modifier.STATIC));
                    var s=as(child(p,c.getMethodSelect()),MemberSelectTree.class);
                    var boxPath=unparen(child(child(p,s),s.getExpression()));var owner=exactBox(boxPath);
                    var point=unparen(child(p,c.getArguments().get(0)));exactCtor(point,vector,3);
                    var newPoint=as(point,NewClassTree.class);
                    accepted.add(point.getLeaf());accepted.add(newPoint.getIdentifier());
                    var rawArgs=new ArrayList<String>();
                    for(var arg:newPoint.getArguments()){primitiveRead(child(point,arg));rawArgs.add(span(arg));}
                    var parts=new ArrayList<String>();
                    String dest=span(boxPath.getLeaf());
                    for(int i=0;i<6;i++)parts.add("("+rawArgs.get(i/2)+") "+(i%2==0?"<=":">=")+" "+dest+"."+FIELDS.get(i));
                    replace(c,"!("+String.join(" || ",parts)+")");
                    sites.add(owner.getSimpleName()+":"+rawArgs);
                }
                void flatten(TreePath p,List<TreePath> leaves) {
                    var q=unparen(p);
                    if(q.getLeaf() instanceof BinaryTree b&&b.getKind()==Tree.Kind.CONDITIONAL_OR){
                        flatten(child(q,b.getLeftOperand()),leaves);flatten(child(q,b.getRightOperand()),leaves);
                    }else leaves.add(q);
                }
                @Override public Void visitUnary(UnaryTree t,Void v){
                    if(!legacy&&t.getKind()==Tree.Kind.LOGICAL_COMPLEMENT) {
                        var clauses=new ArrayList<TreePath>();
                        flatten(child(getCurrentPath(),t.getExpression()),clauses);
                        if(clauses.size()==6&&clauses.get(0).getLeaf() instanceof BinaryTree first&&
                            fields.get(0).equals(symbol(unparen(child(clauses.get(0),first.getRightOperand()))))){
                            Element id=null;String prior=null;var rawArgs=new ArrayList<String>();
                            for(int i=0;i<6;i++){
                                var p=clauses.get(i);var b=as(p,BinaryTree.class);
                                check(b.getKind()==(i%2==0?Tree.Kind.LESS_THAN_EQUAL:Tree.Kind.GREATER_THAN_EQUAL));
                                var l=child(p,b.getLeftOperand());primitiveRead(l);
                                var r=unparen(child(p,b.getRightOperand()));var a=as(r,MemberSelectTree.class);
                                check(fields.get(i).equals(symbol(r)));accepted.add(r.getLeaf());
                                var actual=exactBox(child(r,a.getExpression()));
                                if(id==null)id=actual;else check(id.equals(actual));
                                String x=span(l.getLeaf());
                                check(x.startsWith("(")&&x.endsWith(")"));
                                x=x.substring(1,x.length()-1);
                                if(i%2==0){prior=x;rawArgs.add(x);}else check(x.equals(prior));
                            }
                            sites.add(id.getSimpleName()+":"+rawArgs);
                        }
                    }
                    return super.visitUnary(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(e.getEnclosingElement().equals(box)&&e.getSimpleName().contentEquals("contains")){
                        fromContains(p);
                    }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());
                    if(e.getEnclosingElement().equals(vector))check(accepted.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());
                    check(!Objects.equals(vector,e.getEnclosingElement())&&
                        !(e.getEnclosingElement().equals(box)&&e.getSimpleName().contentEquals("contains")));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                void reference(Tree t){
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(e.equals(vector)||owned.containsKey(e)||!legacy&&fields.contains(e)))check(accepted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){reference(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){reference(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(OLD_VECTOR,"Vec3d").contains(s));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static TreePath unparen(TreePath p){while(p.getLeaf() instanceof ParenthesizedTree x)p=child(p,x.getExpression());return p;}
    private static <T>T as(TreePath p,Class<T> type){check(type.isInstance(p.getLeaf()));return type.cast(p.getLeaf());}
    private static void check(boolean v){if(!v)throw reject();}
    private static IllegalArgumentException reject(){return new IllegalArgumentException("legacy AABB point requires an exact fresh native receiver and side-effect-free primitive local coordinates");}
}
