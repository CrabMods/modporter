package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import java.util.*;

/** Callback evidence from the same attributed actor and graph, not from an isolated synthetic owner. */
final class NativeLinkedTileCallback {
    private static final String OLD="net.minecraft.util.ITickable";
    private static final String NEW="net.minecraft.tileentity.ITickableTileEntity";
    private static final String TILE="net.minecraft.tileentity.TileEntity";
    record Shape(String owner,String file,String body,List<String> facts,List<String> interfaces,int addInterface,int addMember){}
    record Output(String filename,String relative,String text){}

    static Shape read(JavacTask task,TypeElement actor,Map<String,String> units,int phase) {
        var t=Trees.instance(task);
        var p=t.getPath(actor);
        check(p!=null&&p.getParentPath().getLeaf() instanceof CompilationUnitTree,"Expected a top-level emitted tile actor");
        var top=(ClassTree)p.getLeaf();
        var unit=p.getCompilationUnit();
        var nominal=task.getElements().getTypeElement(TILE);
        var nativeTick=task.getElements().getTypeElement(phase==0?OLD:NEW);
        check(nativeTick!=null&&nominal!=null&&t.getPath(nominal)==null&&t.getPath(nativeTick)==null&&
            task.getTypes().isSameType(actor.getSuperclass(),nominal.asType())&&top.getExtendsClause()!=null,
            "Expected direct pinned TileEntity and ticking ABI");
        check(!actor.getModifiers().contains(Modifier.ABSTRACT),"Abstract actor is held");
        var impl=new ArrayList<String>();
        int n=0;
        for(var i:top.getImplementsClause()){
            var ip=child(p,i);
            var symbol=t.getElement(ip);
            if(nativeTick.equals(symbol))n++;
            else{
                check(symbol instanceof TypeElement&&!Set.of(OLD,NEW).contains(symbol.toString()),"Unexpected tick interface");
                impl.add(t.getTypeMirror(ip).toString());
            }
        }
        check(n==(phase==1?0:1),"Missing or duplicate nominal ticking interface in linked actor");
        check(impl.isEmpty(),"Unproved other actor interface is held in a linked source graph");
        var update=method(task,actor,"update",true);
        var up=t.getPath(update);var body=((MethodTree)up.getLeaf()).getBody();
        check(body!=null&&update.getThrownTypes().isEmpty()&&update.getAnnotationMirrors().stream()
            .allMatch(a->a.getAnnotationType().toString().equals("java.lang.Override")),"Unproved public update method");
        if(phase==0){
            check(task.getElements().overrides(update,interfaceMethod(nativeTick,"update"),actor),"Old update is not a native override");
            var ctors=actor.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.CONSTRUCTOR)
                .map(e->(ExecutableElement)e).toList();
            check(ctors.size()==1&&ctors.get(0).getParameters().isEmpty()&&ctors.get(0).getModifiers().contains(Modifier.PUBLIC),
                "Legacy linked actor requires one public no-arg constructor");
            var c=t.getPath(ctors.get(0));
            var cb=((MethodTree)c.getLeaf()).getBody();
            check(t.getSourcePositions().getEndPosition(unit,c.getLeaf())>=0&&cb!=null&&cb.getStatements().size()==1&&cb.getStatements().get(0) instanceof ExpressionStatementTree,
                "Old actor constructor effects are held");
            var st=(ExpressionStatementTree)cb.getStatements().get(0);
            var call=child(child(child(c,cb),st),st.getExpression());
            check(call.getLeaf() instanceof MethodInvocationTree m&&m.getMethodSelect().toString().equals("super")&&m.getArguments().isEmpty()&&
                t.getElement(call) instanceof ExecutableElement e&&e.getEnclosingElement().equals(nominal),"Old constructor is not the native no-arg super call");
        }else{
            var tick=method(task,actor,"tick",phase==2);
            if(phase==2){
                check(task.getElements().overrides(tick,interfaceMethod(nativeTick,"tick"),actor),"Emitted tick does not implement the pinned native hook");
                var tp=t.getPath(tick);var tb=((MethodTree)tp.getLeaf()).getBody();
                check(tb!=null&&tb.getStatements().size()==1&&tb.getStatements().get(0) instanceof ExpressionStatementTree,
                    "Emitted tick has unexpected effects");
                var st=(ExpressionStatementTree)tb.getStatements().get(0);
                var call=child(child(child(tp,tb),st),st.getExpression());
                check(call.getLeaf() instanceof MethodInvocationTree m&&m.getArguments().isEmpty()&&
                    m.getMethodSelect().toString().equals("this.update")&&update.equals(t.getElement(call)),
                    "Emitted tick does not call the admitted public virtual update");
            }
        }
        var file=actor.getSimpleName()+".java";
        var text=Objects.requireNonNull(units.get(file),"Linked actor source is not present");
        var positions=t.getSourcePositions();
        int from=(int)positions.getStartPosition(unit,body),to=(int)positions.getEndPosition(unit,body);
        int at=(int)positions.getEndPosition(unit,top.getImplementsClause().isEmpty()?top.getExtendsClause():top.getImplementsClause().get(top.getImplementsClause().size()-1));
        int end=(int)positions.getEndPosition(unit,top)-1;
        check(from>=0&&to>from&&at>0&&end>at&&text.charAt(end)=='}',"Unstable linked callback insertion points");
        return new Shape(actor.getQualifiedName().toString(),file,text.substring(from,to),
            NativeTileTickForwardingJavacPair.verifyBody(t,actor,update,child(up,body)),List.copyOf(impl),at,end);
    }
    static void same(Shape a,Shape b){
        check(a.owner.equals(b.owner)&&a.body.equals(b.body)&&a.facts.equals(b.facts)&&a.interfaces.equals(b.interfaces),
            "Old and target linked actors differ in callback body, bindings or prior interfaces");
    }
    static Output rewrite(Shape old,Shape now,Map<String,String> units){
        same(old,now);
        var out=new StringBuilder(units.get(now.file));
        out.insert(now.addMember,"\n    @Override public void tick() { this.update(); }\n");
        out.insert(now.addInterface,(now.interfaces.isEmpty()?" implements ":", ")+NEW+" ");
        return new Output(now.file,now.owner.replace('.','/')+".java",out.toString());
    }
    private static ExecutableElement method(JavacTask j,TypeElement actor,String name,boolean present){
        var declarations=j.getElements().getAllMembers(actor).stream()
            .filter(e->e instanceof ExecutableElement x&&x.getSimpleName().contentEquals(name)&&x.getParameters().isEmpty())
            .map(e->(ExecutableElement)e).toList();
        if(!present){
            check(declarations.isEmpty(),"Existing or inherited tick method is held");return null;
        }
        check(declarations.size()==1,"Expected exactly one actor method: "+name);
        var m=declarations.get(0);
        check(m.getEnclosingElement().equals(actor)&&m.getModifiers().contains(Modifier.PUBLIC)&&
            !m.getModifiers().contains(Modifier.STATIC)&&m.getReturnType().getKind()==javax.lang.model.type.TypeKind.VOID,
            "Wrong actor method binding: "+name);
        return m;
    }
    private static ExecutableElement interfaceMethod(TypeElement element,String name){
        return element.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement x&&
            x.getSimpleName().contentEquals(name)&&x.getParameters().isEmpty()).map(e->(ExecutableElement)e)
            .findFirst().orElseThrow();
    }
    private static TreePath child(TreePath p,Tree node){return new TreePath(p,node);}
    private static void check(boolean cond,String reason){if(!cond)throw new IllegalArgumentException(reason);}
}
