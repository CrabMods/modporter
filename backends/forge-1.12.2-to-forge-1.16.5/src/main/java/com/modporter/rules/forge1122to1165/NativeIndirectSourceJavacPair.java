package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** An exact stock indirect source restricted to local ownership and proved readers/public flag setters. */
final class NativeIndirectSourceJavacPair {
    private static final String PKG="net.minecraft.util.";
    private static final String OLD=PKG+"EntityDamageSourceIndirect", NEW=PKG+"IndirectEntityDamageSource";
    private static final String BASE=PKG+"DamageSource", PARENT=PKG+"EntityDamageSource", ENTITY="net.minecraft.entity.Entity";
    private static final List<String> CTOR=List.of("java.lang.String",ENTITY,ENTITY);
    private static final Map<String,String> BASE_READ=Map.of(
        "getDamageType","java.lang.String","isProjectile","boolean","isMagicDamage","boolean","isExplosion","boolean","isFireDamage","boolean");
    private static final Set<String> SET=Set.of("setProjectile","setMagicDamage","setExplosion");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> operations,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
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
                throw new IllegalArgumentException("Indirect damage source attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var types=task.getTypes();
            var owner=task.getElements().getTypeElement(legacy?OLD:NEW);
            var base=task.getElements().getTypeElement(BASE);
            var parent=task.getElements().getTypeElement(PARENT);
            var entity=task.getElements().getTypeElement(ENTITY);
            check(owner!=null&&base!=null&&parent!=null&&entity!=null&&trees.getPath(owner)==null&&trees.getPath(base)==null&&
                trees.getPath(parent)==null&&trees.getPath(entity)==null&&types.isSameType(owner.getSuperclass(),parent.asType())&&
                types.isSameType(parent.getSuperclass(),base.asType()));
            var locals=new IdentityHashMap<Element,Element>();
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();
            var operations=new ArrayList<String>();
            var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
                Element symbol(TreePath path){return trees.getElement(path);}
                ExecutableElement fn(TreePath path){var e=symbol(path);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                String stableType(TreePath p){return trees.getTypeMirror(p).toString().replaceAll("capture#[0-9]+","capture");}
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
                boolean nominal(TypeMirror t,TypeElement expected){return t instanceof DeclaredType d&&expected.equals(d.asElement());}
                boolean mentionsOwner(TypeMirror t){
                    if(t instanceof DeclaredType d)return owner.equals(d.asElement())||d.getTypeArguments().stream().anyMatch(this::mentionsOwner);
                    if(t instanceof ArrayType a)return mentionsOwner(a.getComponentType());
                    if(t instanceof WildcardType w)return w.getExtendsBound()!=null&&mentionsOwner(w.getExtendsBound())||
                        w.getSuperBound()!=null&&mentionsOwner(w.getSuperBound());
                    return false;
                }
                void rename(TreePath p,boolean qualified){
                    var t=p.getLeaf();check(owner.equals(symbol(p)));admitted.add(t);
                    var pos=trees.getSourcePositions();
                    int a=(int)pos.getStartPosition(unit,t),b=(int)pos.getEndPosition(unit,t);
                    check(a>=0&&b>a&&b<=raw.length());
                    var text=raw.substring(a,b);String simple=owner.getSimpleName().toString();
                    check(text.equals(owner.toString())||!qualified&&text.equals(simple));
                    if(legacy)edits.add(new Edit(a,b,text,text.equals(OLD)?NEW:"IndirectEntityDamageSource"));
                }
                boolean hasOwnedRoot(TreePath p){
                    p=unwrap(p);
                    if(p.getLeaf() instanceof NewClassTree)return owner.equals(fn(p).getEnclosingElement());
                    if(p.getLeaf() instanceof IdentifierTree)return locals.containsKey(symbol(p));
                    if(p.getLeaf() instanceof MethodInvocationTree t && t.getMethodSelect() instanceof MemberSelectTree)return
                        SET.contains(fn(p).getSimpleName().toString())&&hasOwnedRoot(receiver(p,t));
                    return false;
                }
                TreePath receiver(TreePath p,MethodInvocationTree n){
                    check(n.getMethodSelect() instanceof MemberSelectTree&&n.getTypeArguments().isEmpty());
                    var sel=(MemberSelectTree)n.getMethodSelect();return child(child(p,sel),sel.getExpression());
                }
                void singlePublic(ExecutableElement e,MethodInvocationTree t){
                    check(e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&
                        e.getParameters().isEmpty()&&t.getArguments().isEmpty());
                }
                void owned(TreePath p){
                    p=unwrap(p);var n=p.getLeaf();var m=method(p);check(m!=null);
                    if(n instanceof NewClassTree ctor){
                        var e=fn(p);
                        check(owner.equals(e.getEnclosingElement())&&e.getModifiers().contains(Modifier.PUBLIC)&&e.getKind()==ElementKind.CONSTRUCTOR&&
                            ctor.getArguments().size()==3&&e.getParameters().stream().map(x->x.asType().toString()).toList().equals(CTOR)&&
                            ctor.getTypeArguments().isEmpty()&&ctor.getClassBody()==null&&ctor.getEnclosingExpression()==null);
                        if(admitted.add(n)){
                            rename(child(p,ctor.getIdentifier()),false);
                            var at=p;operations.add("ctor:"+ctor.getArguments().stream().map(x->stableType(child(at,x))).toList());
                        }
                    }else if(n instanceof IdentifierTree){
                        check(m.equals(locals.get(symbol(p))));admitted.add(n);
                    }else if(n instanceof MethodInvocationTree t){
                        var e=fn(p);singlePublic(e,t);
                        check(base.equals(e.getEnclosingElement())&&SET.contains(e.getSimpleName().toString())&&nominal(e.getReturnType(),base));
                        owned(receiver(p,t));
                        if(admitted.add(n))operations.add("flag:"+e.getSimpleName());
                    }else check(false);
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(symbol(p))){check(!t.isStatic());rename(p,true);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);if(e==null)return super.visitVariable(t,v);
                    var init=t.getInitializer();
                    if(mentionsOwner(e.asType())||(nominal(e.asType(),base)||nominal(e.asType(),parent))&&init!=null&&hasOwnedRoot(child(p,init))){
                        var m=method(p);
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&m!=null&&p.getParentPath().getLeaf() instanceof BlockTree&&init!=null&&
                            t.getModifiers().getAnnotations().isEmpty()&&(nominal(e.asType(),owner)||nominal(e.asType(),base)||nominal(e.asType(),parent)));
                        if(nominal(e.asType(),owner))rename(child(p,t.getType()),false);
                        owned(child(p,init));locals.put(e,m);
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);String name=e.getSimpleName().toString();
                    if(t.getMethodSelect() instanceof MemberSelectTree s && hasOwnedRoot(child(child(p,s),s.getExpression()))){
                        var r=receiver(p,t);singlePublic(e,t);
                        if(SET.contains(name)){
                            if(!admitted.contains(t))check(p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t);
                            owned(p);
                        }else{
                            owned(r);
                            boolean actor=Set.of("getImmediateSource","getTrueSource").contains(name);
                            check(actor?(owner.equals(e.getEnclosingElement())||base.equals(e.getEnclosingElement())||parent.equals(e.getEnclosingElement()))&&
                               nominal(e.getReturnType(),entity):base.equals(e.getEnclosingElement())&&e.getReturnType().toString().equals(BASE_READ.get(name)));
                            operations.add("read:"+name+":"+stableType(p));
                        }
                    }else{
                        check(!owner.equals(e.getEnclosingElement()));
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+stableType(p));
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=fn(getCurrentPath());check(!mentionsOwner(e.getReturnType()));
                    return super.visitMethod(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(owner.equals(e.getEnclosingElement()))check(admitted.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e+":"+stableType(p));
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                void use(Tree t){
                    var e=symbol(getCurrentPath());
                    if(owner.equals(e)||locals.containsKey(e))check(admitted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){use(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!(s.contains(OLD)||s.contains(NEW)||s.equals("EntityDamageSourceIndirect")));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(operations.stream().anyMatch(x->x.startsWith("read:"))&&(!legacy||!edits.isEmpty()));
            return new Proof(List.copyOf(edits),List.copyOf(operations),List.copyOf(surrounding));
        }
    }
    private static void check(boolean condition){
        if(!condition)throw new IllegalArgumentException("Expected stock indirect source with closed local ownership; unknown damage, class observation, subtype or delegation held");
    }
}
