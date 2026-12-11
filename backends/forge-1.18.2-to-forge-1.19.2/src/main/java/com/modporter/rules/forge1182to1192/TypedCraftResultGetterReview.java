package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Finds the legacy player getter only where an existing exact-class check dominates its use. */
final class TypedCraftResultGetterReview {
    private static final String PLAYER="net.minecraft.world.entity.player.Player";
    private static final String PLAYER_EVENT="net.minecraftforge.event.entity.player.PlayerEvent";
    private static final String EVENT=PLAYER_EVENT+".ItemCraftedEvent";
    private static final String BUS="net.minecraftforge.common.MinecraftForge";
    private static final String I_BUS="net.minecraftforge.eventbus.api.IEventBus";

    record Span(String path,String sha,int start,int end,String before,String after) {}
    record Observation(String path,long line,boolean admitted,String reason,int getterCount,List<Span> edits) {}
    private record Handler(HistoricJavaAttribution.Unit u,TreePath path,MethodTree tree,ExecutableElement method,
                           VariableElement event) {}
    private record Site(TreePath path,MemberSelectTree select) {}

    static List<Observation> inspect(List<HistoricJavaAttribution.Unit> units,boolean target) {
        String getter=target?"getEntity":"getPlayer";
        var handlers=new HashMap<ExecutableElement,Handler>();
        var references=new HashMap<ExecutableElement,List<TreePath>>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethod(MethodTree t,Void v){
                if(t.getBody()!=null&&u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m &&
                    m.getParameters().size()==1 && m.getReturnType().getKind()==TypeKind.VOID &&
                    isType(u,m.getParameters().get(0).asType(),EVENT))
                    handlers.put(m,new Handler(u,getCurrentPath(),t,m,m.getParameters().get(0)));
                return super.visitMethod(t,v);
            }
            @Override public Void visitMemberReference(MemberReferenceTree t,Void v){record(getCurrentPath());return super.visitMemberReference(t,v);}
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                record(new TreePath(getCurrentPath(),t.getMethodSelect()));return super.visitMethodInvocation(t,v);
            }
            private void record(TreePath p){
                if(u.trees().getElement(p) instanceof ExecutableElement m)
                    references.computeIfAbsent(m,k->new ArrayList<>()).add(p);
            }
        }.scan(u.tree(),null);

        var out=new ArrayList<Observation>();
        for(var h:handlers.values()){
            var u=h.u;
            var bodyPath=new TreePath(h.path,h.tree.getBody());
            var sites=new ArrayList<Site>();
            var invalid=new ArrayList<String>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    var p=getCurrentPath();var member=p.getParentPath();var parent=member.getParentPath();
                    if(h.event.equals(u.trees().getElement(p))){
                        if(!(member.getLeaf() instanceof MemberSelectTree sel)||sel.getExpression()!=t||
                           !(parent.getLeaf() instanceof MethodInvocationTree call)||call.getMethodSelect()!=sel||
                           !call.getArguments().isEmpty()||!call.getTypeArguments().isEmpty()||
                           !(u.trees().getElement(member) instanceof ExecutableElement m)){
                            invalid.add("Crafted event escapes direct accessor custody");
                        }else if(owns(u,m,PLAYER_EVENT)&&m.getSimpleName().contentEquals(getter)&&isType(u,m.getReturnType(),PLAYER)){
                            for(var q=parent;q!=null&&q!=bodyPath;q=q.getParentPath())
                                if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)
                                    invalid.add("Crafted getter is deferred past the callback");
                            sites.add(new Site(member,sel));
                        }else if(!side(u,m)){
                            invalid.add("Crafted event observes foreign, cancellation or unknown API");
                        }
                    }
                    return super.visitIdentifier(t,v);
                }
            }.scan(bodyPath,null);
            if(sites.isEmpty())continue;
            var line=u.tree().getLineMap().getLineNumber(u.trees().getSourcePositions().getStartPosition(u.tree(),h.tree));
            var refs=references.getOrDefault(h.method,List.of());
            var reason=invalid.isEmpty()?null:invalid.get(0);
            if(reason==null&&!exactGuard(h,bodyPath))reason="Missing existing exact native ItemCraftedEvent gate";
            if(reason==null&&(!h.method.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))||
                             refs.size()!=1||!registered(h,refs.get(0))))
                reason="No closed native Forge callback with existing receiveCanceled=true";
            var spans=new ArrayList<Span>();
            if(reason==null&&!target){
                for(var site:sites){
                    var end=(int)u.trees().getSourcePositions().getEndPosition(u.tree(),site.select);
                    int start=end-getter.length();
                    if(start<0||end>u.source().length()||!u.source().substring(start,end).equals(getter)){
                        reason="Exact original Craft getter span unavailable";break;
                    }
                    spans.add(new Span(u.relativePath(),u.sourceSha(),start,end,getter,"getEntity"));
                }
            }
            out.add(new Observation(u.relativePath(),line,reason==null,reason==null?"Exact stock Craft actor getter":reason,
                                    reason==null?sites.size():0,reason==null?List.copyOf(spans):List.of()));
        }
        out.sort(Comparator.comparing(Observation::path).thenComparingLong(Observation::line));
        return List.copyOf(out);
    }

    private static boolean side(HistoricJavaAttribution.Unit u,ExecutableElement m) {
        var n=m.getSimpleName().toString();
        return owns(u,m,"java.lang.Object")&&n.equals("getClass")&&m.getModifiers().contains(Modifier.FINAL)||
            owns(u,m,EVENT)&&(n.equals("getCrafting")&&isType(u,m.getReturnType(),"net.minecraft.world.item.ItemStack")||
                             n.equals("getInventory")&&isType(u,m.getReturnType(),"net.minecraft.world.Container"));
    }
    private static TreePath unparen(TreePath p) {
        while(p.getLeaf() instanceof ParenthesizedTree paren)p=new TreePath(p,paren.getExpression());
        return p;
    }
    private static boolean exactGuard(Handler h,TreePath body) {
        var statements=h.tree.getBody().getStatements();
        if(statements.isEmpty()||!(statements.get(0) instanceof IfTree g)||g.getElseStatement()!=null)return false;
        StatementTree fail=g.getThenStatement();
        if(fail instanceof BlockTree b&&b.getStatements().size()==1)fail=b.getStatements().get(0);
        if(!(fail instanceof ReturnTree r)||r.getExpression()!=null)return false;
        var guard=unparen(new TreePath(new TreePath(body,g),g.getCondition()));
        if(!(guard.getLeaf() instanceof BinaryTree op)||op.getKind()!=Tree.Kind.NOT_EQUAL_TO)return false;
        var lp=unparen(new TreePath(guard,op.getLeftOperand()));
        var rp=unparen(new TreePath(guard,op.getRightOperand()));
        if(!(lp.getLeaf() instanceof MethodInvocationTree ask)||!ask.getArguments().isEmpty()||
           !(ask.getMethodSelect() instanceof MemberSelectTree sel)||
           !(rp.getLeaf() instanceof MemberSelectTree literal)||!literal.getIdentifier().contentEquals("class"))return false;
        var u=h.u;var call=new TreePath(lp,sel);
        return u.trees().getElement(call) instanceof ExecutableElement m&&owns(u,m,"java.lang.Object")&&
            m.getSimpleName().contentEquals("getClass")&&m.getModifiers().contains(Modifier.FINAL)&&
            h.event.equals(u.trees().getElement(new TreePath(call,sel.getExpression())))&&
            isType(u,u.trees().getTypeMirror(new TreePath(rp,literal.getExpression())),EVENT);
    }
    private static boolean registered(Handler h,TreePath ref) {
        var p=ref.getParentPath();
        if(!(ref.getLeaf() instanceof MemberReferenceTree mr)||mr.getMode()!=MemberReferenceTree.ReferenceMode.INVOKE||
           p==null||!(p.getLeaf() instanceof MethodInvocationTree call)||call.getArguments().size()!=4||
           call.getArguments().get(3)!=mr||!(call.getArguments().get(1) instanceof LiteralTree l)||
           !Boolean.TRUE.equals(l.getValue())||!(call.getArguments().get(2) instanceof MemberSelectTree literal)||
           !literal.getIdentifier().contentEquals("class")||!(call.getMethodSelect() instanceof MemberSelectTree sel))return false;
        var u=h.u;var access=new TreePath(p,sel);
        if(!(u.trees().getElement(access) instanceof ExecutableElement m)||!owns(u,m,I_BUS)||
           !m.getSimpleName().contentEquals("addListener"))return false;
        var receiver=new TreePath(access,sel.getExpression());
        return u.trees().getElement(receiver) instanceof VariableElement owner&&owns(u,owner,BUS)&&
            owner.getSimpleName().contentEquals("EVENT_BUS")&&owner.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&
            isType(u,u.trees().getTypeMirror(new TreePath(new TreePath(p,literal),literal.getExpression())),EVENT);
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element as,String owner) {
        return as.getEnclosingElement() instanceof TypeElement t&&
            t.getQualifiedName().contentEquals(owner)&&u.trees().getPath(t)==null;
    }
    private static boolean isType(HistoricJavaAttribution.Unit u,TypeMirror x,String type) {
        return x instanceof DeclaredType d&&d.asElement() instanceof TypeElement t&&
            t.getQualifiedName().contentEquals(type)&&u.trees().getPath(t)==null;
    }
}
