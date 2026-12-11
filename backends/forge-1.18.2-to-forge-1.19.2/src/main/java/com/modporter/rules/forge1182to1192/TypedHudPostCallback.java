package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;
import java.util.*;

final class TypedHudPostCallback {
    private static final String OLD="net.minecraftforge.client.event.RenderGameOverlayEvent.Post";
    private static final String NEW="net.minecraftforge.client.event.RenderGuiEvent.Post";
    private static final String ALL_OWNER="net.minecraftforge.client.event.RenderGameOverlayEvent.ElementType";
    private static final String BODY_TYPE="net.minecraftforge.client.event.RenderGameOverlayEvent";
    private static final String FORGE="net.minecraftforge.common.MinecraftForge";
    private static final String BUS="net.minecraftforge.eventbus.api.IEventBus";
    record Span(int start,int end,String oldText,String newText) {}

    static List<Span> plan(Trees trees,Elements elements,Types types,ExecutableElement method,String text,
                           List<? extends CompilationUnitTree> completeGraph) {
        if(!method.getModifiers().containsAll(EnumSet.of(Modifier.PRIVATE,Modifier.STATIC)) ||
            method.getReturnType().getKind()!=TypeKind.VOID || method.getParameters().size()!=1) return List.of();
        var event=method.getParameters().get(0);
        if(!named(types,event.asType(),OLD)||!(types.asElement(event.asType()) instanceof TypeElement stockEvent) ||
            trees.getPath(stockEvent)!=null) return List.of();
        var p=trees.getPath(method);
        if(p==null||!(p.getLeaf() instanceof MethodTree decl)||decl.getBody()==null||
            decl.getBody().getStatements().size()<3 || !(decl.getBody().getStatements().get(0) instanceof IfTree exactClass) ||
            !(decl.getBody().getStatements().get(1) instanceof IfTree guard) ||
            guard.getElseStatement()!=null || !(guard.getThenStatement() instanceof ReturnTree ret)||ret.getExpression()!=null)
            return List.of();
        var u=p.getCompilationUnit();
        var pos=trees.getSourcePositions();
        var body=new TreePath(p,decl.getBody());
        var classLiteral=classGuard(trees,types,body,exactClass,event,OLD);
        if(classLiteral==null)return List.of();
        var gp=new TreePath(body,guard);
        var cp=new TreePath(gp,guard.getCondition());
        while(cp.getLeaf() instanceof ParenthesizedTree e)cp=new TreePath(cp,e.getExpression());
        if(!(cp.getLeaf() instanceof BinaryTree condition)||condition.getKind()!=Tree.Kind.NOT_EQUAL_TO||
            !(condition.getLeftOperand() instanceof MethodInvocationTree getType)||
            !(getType.getMethodSelect() instanceof MemberSelectTree selector)||!getType.getArguments().isEmpty())
            return List.of();
        var getter=new TreePath(cp,getType);
        var recv=new TreePath(new TreePath(getter,selector),selector.getExpression());
        if(!event.equals(trees.getElement(recv))||!nativeMember(trees,getter,BODY_TYPE,"getType")) return List.of();
        var rhs=trees.getElement(new TreePath(cp,condition.getRightOperand()));
        if(!(rhs instanceof VariableElement all)||all.getKind()!=ElementKind.ENUM_CONSTANT||
            !all.getSimpleName().contentEquals("ALL")||!(all.getEnclosingElement() instanceof TypeElement owner)||
            !owner.getQualifiedName().contentEquals(ALL_OWNER)||trees.getPath(owner)!=null) return List.of();

        var edits=new ArrayList<Span>();
        if(!add(edits,pos,u,decl.getParameters().get(0).getType(),text,OLD,NEW) ||
           !add(edits,pos,u,classLiteral,text,OLD+".class",NEW+".class")) return List.of();
        long gs=pos.getStartPosition(u,guard), ge=pos.getEndPosition(u,guard);
        if(gs<0||ge<=gs||ge>text.length())return List.of();
        String raw=text.substring((int)gs,(int)ge);
        if(raw.contains("//")||raw.contains("/*")||!raw.contains(ALL_OWNER+".ALL")) return List.of();
        edits.add(new Span((int)gs,(int)ge,raw,""));
        boolean[] invalid={false};
        Set<Tree> allowed=Collections.newSetFromMap(new IdentityHashMap<>());
        new TreePathScanner<Void,Void>(){
            @Override public Void visitIf(IfTree node,Void unused){
                return node==guard||node==exactClass?null:super.visitIf(node,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree node,Void unused) {
                if(!(node.getMethodSelect() instanceof MemberSelectTree member)) return super.visitMethodInvocation(node,unused);
                Tree expression=member.getExpression();
                var loc=new TreePath(new TreePath(getCurrentPath(),member),expression);
                if(event.equals(trees.getElement(loc))){
                    String old=member.getIdentifier().toString();
                    String next=switch(old){case "getMatrixStack"->"getPoseStack";case "getPartialTicks"->"getPartialTick";default->null;};
                    long end=pos.getEndPosition(u,member);
                    if(next==null||!node.getArguments().isEmpty()||!nativeMember(trees,getCurrentPath(),BODY_TYPE,old)||
                       end<old.length()||end>text.length()||!text.substring((int)end-old.length(),(int)end).equals(old))invalid[0]=true;
                    else {
                        edits.add(new Span((int)end-old.length(),(int)end,old,next));
                        allowed.add(expression);
                    }
                }
                return super.visitMethodInvocation(node,unused);
            }
            @Override public Void visitIdentifier(IdentifierTree node,Void unused){
                if(event.equals(trees.getElement(getCurrentPath()))&&!allowed.contains(node))invalid[0]=true;
                return super.visitIdentifier(node,unused);
            }
        }.scan(body,null);
        if(invalid[0]||edits.size()<4||!soleForgeReference(trees,method,completeGraph))return List.of();
        return List.copyOf(edits);
    }

    static boolean verifyTarget(Trees trees,Types types,ExecutableElement selected,List<? extends CompilationUnitTree> graph,
                                int expectedGetterViews) {
        if(!selected.getModifiers().containsAll(EnumSet.of(Modifier.PRIVATE,Modifier.STATIC)) ||
            selected.getParameters().size()!=1 || !named(types,selected.getParameters().get(0).asType(),NEW) ||
            !(types.asElement(selected.getParameters().get(0).asType()) instanceof TypeElement authority) ||
            trees.getPath(authority)!=null || !soleForgeReference(trees,selected,graph)) return false;
        var path=trees.getPath(selected);
        if(path==null||!(path.getLeaf() instanceof MethodTree target)||target.getBody()==null||
           target.getBody().getStatements().isEmpty()||!(target.getBody().getStatements().get(0) instanceof IfTree exactClass))
            return false;
        if(classGuard(trees,types,new TreePath(path,target.getBody()),exactClass,selected.getParameters().get(0),NEW)==null)
            return false;
        int[] observations={0};
        Set<Tree> approved=Collections.newSetFromMap(new IdentityHashMap<>());
        boolean[] invalid={false};
        VariableElement event=selected.getParameters().get(0);
        new TreePathScanner<Void,Void>(){
            @Override public Void visitIf(IfTree n,Void unused){
                return n==exactClass?null:super.visitIf(n,unused);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree n,Void unused){
                if(n.getMethodSelect() instanceof MemberSelectTree callee) {
                    var receiver=new TreePath(new TreePath(getCurrentPath(),callee),callee.getExpression());
                    if(event.equals(trees.getElement(receiver))) {
                        String name=callee.getIdentifier().toString();
                        if(!n.getArguments().isEmpty()||!(name.equals("getPoseStack")||name.equals("getPartialTick"))||
                            !nativeMember(trees,getCurrentPath(),"net.minecraftforge.client.event.RenderGuiEvent",name))
                            invalid[0]=true;
                        else { approved.add(callee.getExpression()); ++observations[0]; }
                    }
                }
                return super.visitMethodInvocation(n,unused);
            }
            @Override public Void visitIdentifier(IdentifierTree n,Void unused) {
                if(event.equals(trees.getElement(getCurrentPath()))&&!approved.contains(n))invalid[0]=true;
                return super.visitIdentifier(n,unused);
            }
        }.scan(path,null);
        return !invalid[0] && observations[0]==expectedGetterViews;
    }

    private static Tree classGuard(Trees trees,Types types,TreePath body,IfTree guard,VariableElement event,String type) {
        if(guard.getElseStatement()!=null||!(guard.getThenStatement() instanceof ReturnTree ret)||ret.getExpression()!=null)
            return null;
        var p=new TreePath(new TreePath(body,guard),guard.getCondition());
        while(p.getLeaf() instanceof ParenthesizedTree e)p=new TreePath(p,e.getExpression());
        if(!(p.getLeaf() instanceof BinaryTree bin)||bin.getKind()!=Tree.Kind.NOT_EQUAL_TO||
           !(bin.getLeftOperand() instanceof MethodInvocationTree getter)||!getter.getArguments().isEmpty() ||
           !(getter.getMethodSelect() instanceof MemberSelectTree select)||
           !(bin.getRightOperand() instanceof MemberSelectTree literal)||!literal.getIdentifier().contentEquals("class"))
            return null;
        var gp=new TreePath(p,getter);
        var receiver=new TreePath(new TreePath(gp,select),select.getExpression());
        var value=new TreePath(new TreePath(p,literal),literal.getExpression());
        if(!event.equals(trees.getElement(receiver))||!nativeMember(trees,gp,"java.lang.Object","getClass")||
           !named(types,trees.getTypeMirror(value),type))return null;
        return literal;
    }

    private static boolean soleForgeReference(Trees trees,ExecutableElement method,List<? extends CompilationUnitTree> graph) {
        int[] exact={0},other={0};
        for(var u:graph)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree n,Void x){
                if(method.equals(trees.getElement(getCurrentPath())))++other[0];
                return super.visitMethodInvocation(n,x);
            }
            @Override public Void visitMemberReference(MemberReferenceTree node,Void x){
                var here=getCurrentPath();
                if(method.equals(trees.getElement(here))){
                    var parent=here.getParentPath();
                    if(parent!=null && parent.getLeaf() instanceof MethodInvocationTree call &&
                        call.getArguments().size()==1 && call.getArguments().get(0)==node &&
                        nativeMember(trees,parent,BUS,"addListener") && call.getMethodSelect() instanceof MemberSelectTree add &&
                        add.getExpression() instanceof MemberSelectTree bus) {
                        var bp=new TreePath(new TreePath(parent,add),bus);
                        var b=trees.getElement(bp);
                        var q=trees.getElement(new TreePath(bp,bus.getExpression()));
                        if(b instanceof VariableElement field && field.getSimpleName().contentEquals("EVENT_BUS") &&
                           field.getEnclosingElement() instanceof TypeElement holder && q==holder &&
                           holder.getQualifiedName().contentEquals(FORGE)&&trees.getPath(holder)==null)++exact[0];
                        else ++other[0];
                    } else ++other[0];
                }
                return super.visitMemberReference(node,x);
            }
        }.scan(u,null);
        return exact[0]==1&&other[0]==0;
    }

    private static boolean nativeMember(Trees trees,TreePath p,String owner,String name) {
        return trees.getElement(p) instanceof ExecutableElement e&&e.getSimpleName().contentEquals(name)&&
              e.getEnclosingElement() instanceof TypeElement t&&t.getQualifiedName().contentEquals(owner)&&trees.getPath(t)==null;
    }
    private static boolean named(Types types,TypeMirror m,String n){
        return m.getKind()==TypeKind.DECLARED&&types.asElement(m) instanceof TypeElement t&&t.getQualifiedName().contentEquals(n);
    }
    private static boolean add(List<Span> edits,SourcePositions positions,CompilationUnitTree u,Tree t,
                               String text,String old,String replacement){
        long a=positions.getStartPosition(u,t), b=positions.getEndPosition(u,t);
        if(a<0||b<=a||b>text.length()||!text.substring((int)a,(int)b).equals(old))return false;
        edits.add(new Span((int)a,(int)b,old,replacement));return true;
    }
}
