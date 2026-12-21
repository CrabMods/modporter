package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed private native server phase or render delta helpers; never changes a public listener descriptor. */
final class NativeServerTickPhaseJavacPair {
    static final String OLD="net.minecraftforge.fml.common.gameevent.TickEvent", NEW="net.minecraftforge.event.TickEvent";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> operations,List<String> surrounding) {}
    enum Variant { SERVER, RENDER }
    static Proof inspect(List<Path> classpath,String filename,String raw,boolean legacy,Variant variant)throws Exception{
        boolean render=variant==Variant.RENDER;
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean unused){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var diagnostic:diagnostics.getDiagnostics())if(diagnostic.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("tick payload attribution failed: "+diagnostic.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            String prefix=legacy?OLD:NEW;
            String constructorOperation=render?"new-native-render-tick-delta":"new-native-server-tick-phase";
            var outer=Objects.requireNonNull(task.getElements().getTypeElement(prefix));
            var event=Objects.requireNonNull(task.getElements().getTypeElement(prefix+(render?".RenderTickEvent":".ServerTickEvent")));
            var phase=Objects.requireNonNull(task.getElements().getTypeElement(prefix+".Phase"));
            var family=Set.of(outer,event,phase);
            for(var item:family)check(trees.getPath(item)==null);
            var edits=new ArrayList<Edit>();var ops=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var helperMethods=Collections.newSetFromMap(new IdentityHashMap<ExecutableElement,Boolean>());
            var declarations=new IdentityHashMap<Element,MethodTree>();
            var used=Collections.newSetFromMap(new IdentityHashMap<ExecutableElement,Boolean>());
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>(){
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=(ExecutableElement)trees.getElement(getCurrentPath());
                    var params=e.getParameters();
                    if(params.stream().anyMatch(p->p.asType().toString().equals(event.toString()))){
                        var returnKind=e.getReturnType().getKind();
                        check(e.getModifiers().contains(Modifier.PRIVATE)&&
                            (returnKind==TypeKind.BOOLEAN||render&&Set.of(TypeKind.FLOAT,TypeKind.INT).contains(returnKind))&&params.size()==1&&
                            params.get(0).asType().toString().equals(event.toString())&&t.getBody()!=null&&t.getModifiers().getAnnotations().isEmpty());
                        helperMethods.add(e);
                    }
                    return super.visitMethod(t,v);
                }
            }.scan(unit,null);
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element symbol(TreePath p){return trees.getElement(p);}
                boolean is(TreePath p,Element e){return e.equals(symbol(p));}
                boolean inFamily(Element e){return e!=null&&family.contains(e);}
                MethodTree method(TreePath p){
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        var t=q.getLeaf();
                        if(t instanceof LambdaExpressionTree||t instanceof ClassTree)return null;
                        if(t instanceof MethodTree m)return m;
                    }
                    return null;
                }
                void edit(Tree t) {
                    int start=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int end=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    check(start>=0&&end>start&&end<=raw.length());
                    var token=raw.substring(start,end);
                    check(token.equals(OLD)||token.startsWith(OLD+"."));
                    edits.add(new Edit(start,start+OLD.length(),OLD,NEW));
                }
                void type(TreePath p) {
                    check(inFamily(symbol(p)));
                    accepted.add(p.getLeaf());
                    if(legacy&&p.getLeaf().toString().startsWith(OLD))edit(p.getLeaf());
                    for(var q=p;q.getLeaf() instanceof MemberSelectTree m;){
                        q=child(q,m.getExpression());var e=symbol(q);
                        if(e!=null&&family.contains(e))accepted.add(q.getLeaf());
                    }
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var q=child(getCurrentPath(),t.getQualifiedIdentifier());
                    String n=q.getLeaf().toString();
                    if(n.startsWith(prefix)){
                        check(!t.isStatic()&&!n.endsWith(".*")&&inFamily(symbol(q)));
                        type(q);
                    }
                    return super.visitImport(t,v);
                }
                void constant(TreePath path){
                    var p=unparen(path);
                    var leaf=as(p,MemberSelectTree.class);var e=symbol(p);
                    check(e instanceof VariableElement&&phase.equals(e.getEnclosingElement())&&
                        e.getKind()==ElementKind.ENUM_CONSTANT&&Set.of("START","END").contains(e.getSimpleName().toString()));
                    var q=child(p,leaf.getExpression());check(is(q,phase));type(q);accepted.add(leaf);
                    ops.add("phase:"+e.getSimpleName());
                }
                void phases(TreePath path){
                    var p=unparen(path);
                    if(p.getLeaf() instanceof ConditionalExpressionTree t){
                        phases(child(p,t.getTrueExpression()));phases(child(p,t.getFalseExpression()));
                    }else constant(p);
                }
                void receiver(TreePath p) {
                    var e=symbol(p);
                    check(e!=null&&p.getLeaf() instanceof IdentifierTree&&declarations.get(e)==method(p)&&method(p)!=null);
                    accepted.add(p.getLeaf());
                }
                boolean isEventField(TreePath p){
                    var e=symbol(p);
                    return p.getLeaf() instanceof MemberSelectTree&&e!=null&&e.getKind()==ElementKind.FIELD&&
                        e.getEnclosingElement().equals(outer)&&e.getSimpleName().contentEquals("phase")&&e.asType().toString().equals(phase.toString());
                }
                @Override public Void visitBinary(BinaryTree t,Void v){
                    var p=getCurrentPath();var l=unparen(child(p,t.getLeftOperand()));var r=unparen(child(p,t.getRightOperand()));
                    if(isEventField(l)||isEventField(r)){
                        check(isEventField(l)!=isEventField(r)&&Set.of(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO).contains(t.getKind()));
                        var f=isEventField(l)?l:r;var c=isEventField(l)?r:l;
                        receiver(child(f,as(f,MemberSelectTree.class).getExpression()));
                        constant(c);accepted.add(f.getLeaf());ops.add("compare:"+t.getKind());
                    }
                    return super.visitBinary(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var p=getCurrentPath();
                    if(helperMethods.contains(symbol(p))){
                        var param=t.getParameters().get(0);
                        var pp=child(p,param);
                        declarations.put(symbol(pp),t); type(child(pp,param.getType()));
                        ops.add("private-phase-helper:"+t.getName());
                    }
                    return super.visitMethod(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    if(e!=null&&e.asType().toString().equals(event.toString())&&e.getKind()!=ElementKind.PARAMETER){
                        var m=method(p);
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&m!=null);
                        var init=child(p,t.getInitializer());var call=as(init,NewClassTree.class);
                        var ctor=symbol(init);
                        check(ctor instanceof ExecutableElement&&ctor.getEnclosingElement().equals(event)&&
                            ((ExecutableElement)ctor).getParameters().size()==(render?2:1)&&
                            ((ExecutableElement)ctor).getParameters().get(0).asType().toString().equals(phase.toString())&&
                            call.getClassBody()==null&&call.getEnclosingExpression()==null&&call.getTypeArguments().isEmpty());
                        type(child(p,t.getType()));type(child(init,call.getIdentifier()));
                        phases(child(init,call.getArguments().get(0)));
                        if(render) {
                            check(((ExecutableElement)ctor).getParameters().get(1).asType().getKind()==TypeKind.FLOAT&&
                                trees.getTypeMirror(child(init,call.getArguments().get(1))).getKind()==TypeKind.FLOAT);
                        }
                        accepted.add(call);
                        declarations.put(e,m);ops.add(constructorOperation);
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    check(e instanceof ExecutableElement);
                    if(helperMethods.contains(e)){
                        var sel=child(p,t.getMethodSelect());
                        check(t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&
                            (sel.getLeaf() instanceof IdentifierTree||sel.getLeaf() instanceof MemberSelectTree m&&
                                m.getExpression() instanceof IdentifierTree i&&i.getName().contentEquals("this")));
                        accepted.add(sel.getLeaf());receiver(unparen(child(p,t.getArguments().get(0))));
                        used.add((ExecutableElement)e);ops.add("call-private-phase-helper:"+e.getSimpleName());
                    }else {
                        check(!inFamily(e.getEnclosingElement()));
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+((ExecutableElement)e).getReturnType());
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=symbol(getCurrentPath());check(e!=null);
                    if(!accepted.contains(t)){check(!inFamily(e.getEnclosingElement()));surrounding.add("new:"+e.getEnclosingElement()+":"+e);}
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=symbol(getCurrentPath());
                    check(e!=null&&!inFamily(e.getEnclosingElement())&&!helperMethods.contains(e));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                void reference(Tree t){
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(family.contains(e)||inFamily(e.getEnclosingElement())||declarations.containsKey(e)||helperMethods.contains(e)))
                        check(accepted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){reference(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    if(render&&e!=null&&e.getKind()==ElementKind.FIELD&&e.getEnclosingElement().equals(event)&&
                        e.getSimpleName().contentEquals("renderTickTime")){
                        check(e.asType().getKind()==TypeKind.FLOAT&&e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&
                            !e.getModifiers().contains(Modifier.STATIC));
                        receiver(child(p,t.getExpression()));accepted.add(t);ops.add("render-float-read");
                    }
                    reference(t);return super.visitMemberSelect(t,v);
                }
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!s.contains(OLD)&&
                        !Set.of("ServerTickEvent","RenderTickEvent","TickEvent","net.minecraftforge.fml.common.gameevent").contains(s));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(!helperMethods.isEmpty()&&used.equals(helperMethods)&&ops.contains(constructorOperation)&&(render?ops.contains("render-float-read"):ops.stream().anyMatch(s->s.startsWith("compare"))));
            return new Proof(List.copyOf(edits),List.copyOf(ops),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static TreePath unparen(TreePath p){while(p.getLeaf() instanceof ParenthesizedTree x)p=child(p,x.getExpression());return p;}
    private static <T>T as(TreePath p,Class<T> type){check(type.isInstance(p.getLeaf()));return type.cast(p.getLeaf());}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("no exact closed private native tick payload proof");}
}
