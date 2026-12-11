package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Only read a stock Tuple created in this lexical method or traversed from its closed stock list. */
final class NativeTupleJavacPair {
    private static final String TUPLE="net.minecraft.util.Tuple", LIST="java.util.List", ARRAY="java.util.ArrayList";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> operations,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean old)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,
                List.of(NativeRegistryCompilerCompanions.unit(filename,raw)));
            var units=task.parse(); task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native Tuple attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var types=task.getTypes();
            var tuple=task.getElements().getTypeElement(TUPLE);
            var list=task.getElements().getTypeElement(LIST);
            var array=task.getElements().getTypeElement(ARRAY);
            check(tuple!=null && trees.getPath(tuple)==null);
            var owners=new IdentityHashMap<Element,Element>();
            var lists=new IdentityHashMap<Element,Element>();
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();
            var operations=new ArrayList<String>();
            var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element symbol(TreePath path){return trees.getElement(path);}
                ExecutableElement executable(TreePath path){var e=symbol(path);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
                TreePath unwrap(TreePath p){
                    while(p.getLeaf() instanceof ParenthesizedTree t)p=child(p,t.getExpression());
                    return p;
                }
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return symbol(q);
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                    }
                    return null;
                }
                boolean nominal(TypeMirror t,TypeElement e){return t instanceof DeclaredType d&&e.equals(d.asElement());}
                boolean tupleType(TypeMirror t){
                    if(!(t instanceof DeclaredType d)||!tuple.equals(d.asElement())||d.getTypeArguments().size()!=2)return false;
                    return d.getTypeArguments().stream().noneMatch(this::mentionsTuple);
                }
                boolean mentionsTuple(TypeMirror t){
                    if(t instanceof DeclaredType d)return tuple.equals(d.asElement())||d.getTypeArguments().stream().anyMatch(this::mentionsTuple);
                    if(t instanceof ArrayType a)return mentionsTuple(a.getComponentType());
                    if(t instanceof WildcardType w)return w.getExtendsBound()!=null&&mentionsTuple(w.getExtendsBound())||
                        w.getSuperBound()!=null&&mentionsTuple(w.getSuperBound());
                    return false;
                }
                boolean listType(TypeMirror t){
                    return t instanceof DeclaredType d&&(list.equals(d.asElement())||array.equals(d.asElement()))&&
                        d.getTypeArguments().size()==1&&tupleType(d.getTypeArguments().get(0));
                }
                void stockCtor(TreePath p,TypeElement expected){
                    p=unwrap(p); check(p.getLeaf() instanceof NewClassTree);
                    var n=(NewClassTree)p.getLeaf();var ctor=executable(p);
                    var wanted=expected.equals(tuple)?List.of("java.lang.Object","java.lang.Object"):List.of();
                    check(ctor.getKind()==ElementKind.CONSTRUCTOR&&expected.equals(ctor.getEnclosingElement())&&
                        ctor.getModifiers().contains(Modifier.PUBLIC)&&n.getClassBody()==null&&n.getEnclosingExpression()==null&&
                        n.getTypeArguments().isEmpty()&&n.getArguments().size()==wanted.size()&&
                        ctor.getParameters().stream().map(x->types.erasure(x.asType()).toString()).toList().equals(wanted));
                    check(expected.equals(tuple)?tupleType(trees.getTypeMirror(p)):listType(trees.getTypeMirror(p)));
                    if(admitted.add(n))operations.add("new:"+expected+":"+trees.getTypeMirror(p));
                }
                Element directLocal(TreePath p,Map<Element,Element> active){
                    p=unwrap(p);var e=symbol(p);var m=method(p);
                    check(p.getLeaf() instanceof IdentifierTree&&m!=null&&m.equals(active.get(e)));
                    admitted.add(p.getLeaf());return e;
                }
                TreePath receiver(TreePath p,MethodInvocationTree t){
                    check(t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty());
                    var sel=(MemberSelectTree)t.getMethodSelect();return child(child(p,sel),sel.getExpression());
                }
                void rename(MemberSelectTree sel,String from,String to){
                    int end=(int)trees.getSourcePositions().getEndPosition(unit,sel);
                    check(end>=from.length()&&raw.substring(end-from.length(),end).equals(from));
                    if(old)edits.add(new Edit(end-from.length(),end,from,to));
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);if(e==null||!mentionsTuple(e.asType()))return super.visitVariable(t,v);
                    var parent=p.getParentPath().getLeaf();var m=method(p);
                    check(e.getKind()==ElementKind.LOCAL_VARIABLE&&m!=null&&t.getModifiers().getAnnotations().isEmpty());
                    if(listType(e.asType())){
                        check(parent instanceof BlockTree&&t.getInitializer()!=null);
                        stockCtor(child(p,t.getInitializer()),array);lists.put(e,m);
                    }else{
                        check(tupleType(e.asType()));
                        if(parent instanceof EnhancedForLoopTree loop&&loop.getVariable()==t){
                            directLocal(child(p.getParentPath(),loop.getExpression()),lists);
                            operations.add("stock-list-iteration:"+e.asType());
                        }else {
                            check(parent instanceof BlockTree&&t.getInitializer()!=null);
                            stockCtor(child(p,t.getInitializer()),tuple);
                        }
                        owners.put(e,m);
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=executable(getCurrentPath());
                    check(!mentionsTuple(e.getReturnType()));
                    return super.visitMethod(t,v);
                }
                @Override public Void visitClass(ClassTree t,Void v){
                    if(t.getExtendsClause()!=null)check(!mentionsTuple(trees.getTypeMirror(child(getCurrentPath(),t.getExtendsClause()))));
                    return super.visitClass(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=executable(p);var member=e.getSimpleName().toString();
                    if(tuple.equals(e.getEnclosingElement())){
                        String fromA=old?"getFirst":"getA",fromB=old?"getSecond":"getB";
                        check(member.equals(fromA)||member.equals(fromB));
                        check(e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&
                            t.getArguments().isEmpty()&&e.getParameters().isEmpty()&&
                            e.getReturnType().getKind()==TypeKind.TYPEVAR&&
                            types.erasure(e.getReturnType()).toString().equals("java.lang.Object"));
                        var rawRecv=unwrap(receiver(p,t));
                        if(rawRecv.getLeaf() instanceof NewClassTree)stockCtor(rawRecv,tuple);
                        else directLocal(rawRecv,owners);
                        boolean first=member.equals(fromA);
                        rename((MemberSelectTree)t.getMethodSelect(),member,first?"getA":"getB");
                        operations.add((first?"getter:A":"getter:B")+":"+trees.getTypeMirror(p));
                    }else if(t.getMethodSelect() instanceof MemberSelectTree s&&
                        lists.containsKey(symbol(unwrap(child(child(p,s),s.getExpression()))))){
                        var r=receiver(p,t);directLocal(r,lists);
                        check((e.getEnclosingElement().equals(list)||e.getEnclosingElement().equals(array))&&
                            e.getSimpleName().contentEquals("add")&&e.getParameters().size()==1&&t.getArguments().size()==1&&
                            types.erasure(e.getParameters().get(0).asType()).toString().equals("java.lang.Object")&&
                            e.getReturnType().getKind()==TypeKind.BOOLEAN&&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t);
                        var in=unwrap(child(p,t.getArguments().get(0)));
                        if(in.getLeaf() instanceof NewClassTree)stockCtor(in,tuple);else directLocal(in,owners);
                        operations.add("append-stock:"+trees.getTypeMirror(in));
                    }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+trees.getTypeMirror(p));
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitEnhancedForLoop(EnhancedForLoopTree t,Void v){
                    var p=getCurrentPath();
                    if(listType(trees.getTypeMirror(child(p,t.getExpression())))){
                        var decl=symbol(child(p,t.getVariable()));check(decl!=null&&tupleType(decl.asType()));
                    }
                    return super.visitEnhancedForLoop(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=executable(getCurrentPath());check(!tuple.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=executable(getCurrentPath());
                    if(tuple.equals(e.getEnclosingElement())||listType(trees.getTypeMirror(getCurrentPath())))check(admitted.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                void use(Tree t){
                    var e=symbol(getCurrentPath());
                    if(owners.containsKey(e)||lists.containsKey(e))check(admitted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){use(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(TUPLE,"getFirst","getSecond").contains(s));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(operations.stream().anyMatch(s->s.startsWith("getter:")));
            return new Proof(List.copyOf(edits),List.copyOf(operations),List.copyOf(surrounding));
        }
    }
    private static void check(boolean condition){
        if(!condition)throw new IllegalArgumentException("Expected owned native Tuple and exact getter; borrowed, open or nested receiver held");
    }
}
