package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Scalar norm of a closed, finite native vector; no general Vec3d alias or NaN normalization. */
final class NativeVectorNormJavacPair {
    static final String OLD="net.minecraft.util.math.Vec3d", NEW="net.minecraft.util.math.vector.Vector3d";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> library,String filename,String raw,boolean legacy) throws Exception {
        var tool=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=tool.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,library);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean x){return raw;}
            };
            var compiler=(JavacTask)tool.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=compiler.parse();
            compiler.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("closed finite vector attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(compiler);
            String fqn=legacy?OLD:NEW;
            String simple=legacy?"Vec3d":"Vector3d";
            var vec=Objects.requireNonNull(compiler.getElements().getTypeElement(fqn));
            require(trees.getPath(vec)==null);
            var edits=new ArrayList<Edit>();
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var sites=new ArrayList<String>();
            var surroundings=new ArrayList<String>();
            var guarded=new IdentityHashMap<MethodTree,FiniteGuard>();
            var consumed=Collections.newSetFromMap(new IdentityHashMap<Element,Boolean>());
            var owned=Collections.newSetFromMap(new IdentityHashMap<Element,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                private Element symbol(TreePath p){return trees.getElement(p);}
                private String type(TreePath p){return trees.getTypeMirror(p).toString();}
                private ExecutableElement call(TreePath p){
                    var x=symbol(p);require(x instanceof ExecutableElement);return (ExecutableElement)x;
                }
                private TreePath receiver(TreePath p){
                    var select=child(p,shape(p,MethodInvocationTree.class).getMethodSelect());
                    return child(select,shape(select,MemberSelectTree.class).getExpression());
                }
                private void edit(Tree t,String from,String to) {
                    if(!legacy)return;
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    replace(a,b,from,to);
                }
                private void replace(int a,int b,String from,String to) {
                    require(a>=0 && b>a && b<=raw.length() && raw.substring(a,b).equals(from));
                    edits.add(new Edit(a,b,from,to));
                }
                private boolean finite(TreePath path) {
                    var p=unparen(path);
                    var kind=trees.getTypeMirror(p).getKind();
                    if(Set.of(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG).contains(kind))return true;
                    if(kind!=TypeKind.FLOAT&&kind!=TypeKind.DOUBLE)return false;
                    if(p.getLeaf() instanceof LiteralTree literal && literal.getValue() instanceof Number n)
                        return Double.isFinite(n.doubleValue());
                    if(p.getLeaf() instanceof TypeCastTree cast) {
                        // Narrowing double to float may overflow even when the input is finite.
                        var source=child(p,cast.getExpression());
                        return kind==TypeKind.DOUBLE && finite(source);
                    }
                    if(p.getLeaf() instanceof UnaryTree u &&
                        (u.getKind()==Tree.Kind.UNARY_PLUS||u.getKind()==Tree.Kind.UNARY_MINUS))return finite(child(p,u.getExpression()));
                    var value=symbol(p);
                    if(value instanceof VariableElement v && v.getConstantValue() instanceof Number n)
                        return Double.isFinite(n.doubleValue());
                    if(!(p.getLeaf() instanceof IdentifierTree) || value==null || value.getKind()!=ElementKind.PARAMETER)return false;
                    for(var cursor=p;cursor.getParentPath()!=null;cursor=cursor.getParentPath()) {
                        var parent=cursor.getParentPath().getLeaf();
                        if(parent instanceof LambdaExpressionTree||parent instanceof ClassTree)return false;
                        if(parent instanceof MethodTree method){
                            var proof=guarded.get(method);
                            if(proof==null||!proof.variables().contains(value))return false;
                            for(var stanza=p;stanza.getParentPath()!=null;stanza=stanza.getParentPath()){
                                if(stanza.getLeaf()==proof.statement())return false;
                                if(stanza.getLeaf()==method)return true;
                            }
                            return false;
                        }
                    }
                    return false;
                }
                private void construction(TreePath p) {
                    var make=shape(p,NewClassTree.class);var ctor=call(p);
                    require(ctor.getEnclosingElement().equals(vec) && make.getClassBody()==null &&
                        ctor.getParameters().size()==3 && make.getArguments().size()==3 &&
                        ctor.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE) &&
                        Objects.equals(symbol(child(p,make.getIdentifier())),vec));
                    for(var expr:make.getArguments())require(finite(child(p,expr)));
                }
                private VariableElement finiteParameter(TreePath condition,ExecutableElement owner) {
                    var p=unparen(condition);
                    var test=shape(p,MethodInvocationTree.class);var e=call(p);
                    String origin=e.getEnclosingElement().toString();
                    require(Set.of("java.lang.Double","java.lang.Float").contains(origin) &&
                        trees.getPath(e.getEnclosingElement())==null && e.getSimpleName().contentEquals("isFinite") &&
                        e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) &&
                        e.getParameters().size()==1 && test.getArguments().size()==1 &&
                        Objects.equals(symbol(receiver(p)),e.getEnclosingElement()));
                    var arg=unparen(child(p,test.getArguments().get(0)));
                    var param=symbol(arg);
                    require(arg.getLeaf() instanceof IdentifierTree && param instanceof VariableElement &&
                        param.getKind()==ElementKind.PARAMETER && param.getEnclosingElement().equals(owner) &&
                        e.getParameters().get(0).asType().getKind()==param.asType().getKind());
                    return (VariableElement)param;
                }
                private void conjuncts(TreePath test,ExecutableElement owner,Set<Element> facts) {
                    var p=unparen(test);
                    if(p.getLeaf() instanceof BinaryTree b && b.getKind()==Tree.Kind.CONDITIONAL_AND){
                        conjuncts(child(p,b.getLeftOperand()),owner,facts);
                        conjuncts(child(p,b.getRightOperand()),owner,facts);
                    } else facts.add(finiteParameter(p,owner));
                }
                private void disjuncts(TreePath test,ExecutableElement owner,Set<Element> facts) {
                    var p=unparen(test);
                    if(p.getLeaf() instanceof BinaryTree b && b.getKind()==Tree.Kind.CONDITIONAL_OR){
                        disjuncts(child(p,b.getLeftOperand()),owner,facts);
                        disjuncts(child(p,b.getRightOperand()),owner,facts);
                    } else {
                        var n=shape(p,UnaryTree.class);
                        require(n.getKind()==Tree.Kind.LOGICAL_COMPLEMENT);
                        facts.add(finiteParameter(child(p,n.getExpression()),owner));
                    }
                }
                private FiniteGuard guard(TreePath p,MethodTree m) {
                    if(m.getBody()==null||m.getBody().getStatements().isEmpty()||
                        !(m.getBody().getStatements().get(0) instanceof IfTree first)||first.getElseStatement()!=null)return null;
                    var branch=first.getThenStatement();
                    if(branch instanceof BlockTree block && block.getStatements().size()==1)branch=block.getStatements().get(0);
                    if(!(branch instanceof ReturnTree))return null;
                    var cond=unparen(child(child(child(p,m.getBody()),first),first.getCondition()));
                    var facts=Collections.newSetFromMap(new IdentityHashMap<Element,Boolean>());
                    try {
                        if(cond.getLeaf() instanceof UnaryTree u && u.getKind()==Tree.Kind.LOGICAL_COMPLEMENT)
                            conjuncts(child(cond,u.getExpression()),call(p),facts);
                        else disjuncts(cond,call(p),facts);
                        return new FiniteGuard(first,Set.copyOf(facts));
                    } catch(IllegalArgumentException rejected){return null;}
                }
                @Override public Void visitMethod(MethodTree m,Void unused){
                    var proof=guard(getCurrentPath(),m);if(proof!=null)guarded.put(m,proof);
                    return super.visitMethod(m,unused);
                }
                private void notMutated(TreePath p) {
                    var e=symbol(p);
                    if(e!=null)require(!owned.contains(e) && guarded.values().stream().noneMatch(g->g.variables().contains(e)));
                }
                @Override public Void visitAssignment(AssignmentTree n,Void v){
                    notMutated(child(getCurrentPath(),n.getVariable()));return super.visitAssignment(n,v);
                }
                @Override public Void visitCompoundAssignment(CompoundAssignmentTree n,Void v){
                    notMutated(child(getCurrentPath(),n.getVariable()));return super.visitCompoundAssignment(n,v);
                }
                @Override public Void visitUnary(UnaryTree n,Void v) {
                    if(Set.of(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.POSTFIX_INCREMENT,
                        Tree.Kind.PREFIX_DECREMENT,Tree.Kind.POSTFIX_DECREMENT).contains(n.getKind()))
                        notMutated(child(getCurrentPath(),n.getExpression()));
                    return super.visitUnary(n,v);
                }
                @Override public Void visitImport(ImportTree i,Void v) {
                    var n=i.getQualifiedIdentifier().toString();
                    if(n.equals(fqn)){require(!i.isStatic());edit(i.getQualifiedIdentifier(),OLD,NEW);}
                    require(!i.isStatic()||!n.startsWith(fqn+"."));
                    return null;
                }
                @Override public Void visitVariable(VariableTree n,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    if(e instanceof VariableElement local && local.asType().toString().equals(fqn)){
                        require(local.getKind()==ElementKind.LOCAL_VARIABLE && n.getInitializer() instanceof NewClassTree &&
                            Objects.equals(symbol(child(p,n.getType())),vec));
                        construction(child(p,n.getInitializer()));
                        owned.add(local);accepted.add(n.getType());accepted.add(n.getInitializer());
                        edit(n.getType(),simple,"Vector3d");
                    }
                    return super.visitVariable(n,v);
                }
                @Override public Void visitNewClass(NewClassTree n,Void v) {
                    var p=getCurrentPath();var e=call(p);
                    if(e.getEnclosingElement().equals(vec)){
                        require(accepted.contains(n));
                        construction(p);accepted.add(n.getIdentifier());edit(n.getIdentifier(),simple,"Vector3d");
                    } else surroundings.add("ctor:"+e.getEnclosingElement()+"#"+e+":"+type(p));
                    return super.visitNewClass(n,v);
                }
                private boolean sameMethod(TreePath p,Element local){
                    for(var at=p;at!=null;at=at.getParentPath()){
                        if(at.getLeaf() instanceof LambdaExpressionTree || at.getLeaf() instanceof ClassTree)return false;
                        if(at.getLeaf() instanceof MethodTree)return Objects.equals(symbol(at),local.getEnclosingElement());
                    }
                    return false;
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){
                    var p=getCurrentPath();var e=call(p);
                    if(e.getEnclosingElement().equals(vec)){
                        String name=e.getSimpleName().toString();
                        String length=legacy?"lengthVector":"length";
                        require((name.equals(length)||name.equals("lengthSquared"))&&e.getParameters().isEmpty() &&
                            e.getReturnType().getKind()==TypeKind.DOUBLE && n.getTypeArguments().isEmpty() &&
                            e.getModifiers().contains(Modifier.PUBLIC) && !e.getModifiers().contains(Modifier.STATIC));
                        var instance=unparen(receiver(p));
                        if(instance.getLeaf() instanceof NewClassTree)construction(instance);
                        else{
                            var local=symbol(instance);
                            require(instance.getLeaf() instanceof IdentifierTree && owned.contains(local) && sameMethod(instance,local));
                            consumed.add(local);
                        }
                        accepted.add(instance.getLeaf());
                        sites.add(name.equals(length)?"native-float-rounded-length":"native-double-length-squared");
                        if(legacy && name.equals(length)){
                            int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,n.getMethodSelect()));
                            replace(b-"lengthVector".length(),b,"lengthVector","length");
                        }
                    } else surroundings.add("call:"+e.getEnclosingElement()+"#"+e+":"+type(p));
                    return super.visitMethodInvocation(n,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n,Void v){
                    var p=getCurrentPath();var e=call(p);
                    require(!e.getEnclosingElement().equals(vec));
                    surroundings.add("ref:"+e.getEnclosingElement()+"#"+e+":"+type(p));
                    return super.visitMemberReference(n,v);
                }
                private void checkUse(Tree n){
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(e.equals(vec)||e instanceof VariableElement local && local.asType().toString().equals(fqn)))
                        require(accepted.contains(n));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){checkUse(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){checkUse(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String text)require(!Set.of(OLD,NEW,"lengthVector").contains(text));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            require(!sites.isEmpty() && consumed.containsAll(owned));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surroundings));
        }
    }
    private record FiniteGuard(IfTree statement,Set<Element> variables){}
    private static TreePath child(TreePath p,Tree t){require(t!=null);return new TreePath(p,t);}
    private static TreePath unparen(TreePath p){
        while(p.getLeaf() instanceof ParenthesizedTree n)p=child(p,n.getExpression());
        return p;
    }
    private static <T extends Tree>T shape(TreePath p,Class<T> any){require(any.isInstance(p.getLeaf()));return any.cast(p.getLeaf());}
    private static void require(boolean ok){if(!ok)throw new IllegalArgumentException("no closed provably finite native vector norm");}
}
