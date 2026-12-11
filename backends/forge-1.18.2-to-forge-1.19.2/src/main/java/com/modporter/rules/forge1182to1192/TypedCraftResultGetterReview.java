package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Finds verified old receiver getter calls dominated by an existing exact runtime class check. */
final class TypedCraftResultGetterReview {
    private static final String PLAYER="net.minecraft.world.entity.player.Player";
    private static final String PLAYER_EVENT="net.minecraftforge.event.entity.player.PlayerEvent";
    private static final String CRAFT_EVENT=PLAYER_EVENT+".ItemCraftedEvent";
    private static final String ANVIL_EVENT="net.minecraftforge.event.entity.player.AnvilRepairEvent";
    private static final String ITEM_STACK="net.minecraft.world.item.ItemStack";
    private static final String LIVING_EVENT="net.minecraftforge.event.entity.living.LivingEvent";
    private static final String LIVING_ENTITY="net.minecraft.world.entity.LivingEntity";
    private static final String ATTACK="net.minecraftforge.event.entity.living.LivingAttackEvent";
    private static final String HURT="net.minecraftforge.event.entity.living.LivingHurtEvent";
    private static final String FINAL_DAMAGE="net.minecraftforge.event.entity.living.LivingDamageEvent";
    private static final String RESULT_EVENT="net.minecraftforge.eventbus.api.Event";
    private record Gate(String event,String owner,String oldGetter,String actor,boolean craft){}
    private static final Gate CRAFT=new Gate(CRAFT_EVENT,PLAYER_EVENT,"getPlayer",PLAYER,true);
    private static final Gate ATTACK_GATE=new Gate(ATTACK,LIVING_EVENT,"getEntityLiving",LIVING_ENTITY,false);
    private static final Gate HURT_GATE=new Gate(HURT,LIVING_EVENT,"getEntityLiving",LIVING_ENTITY,false);
    private static final Gate ANVIL=new Gate(ANVIL_EVENT,PLAYER_EVENT,"getPlayer",PLAYER,false);
    private static final Gate FINAL_DAMAGE_GATE=new Gate(FINAL_DAMAGE,LIVING_EVENT,"getEntityLiving",LIVING_ENTITY,false);
    private record Getter(String owner,String source,String target,String type){}
    private static final List<Getter> ANVIL_STACKS=List.of(
        new Getter(ANVIL_EVENT,"getItemInput","getLeft",ITEM_STACK),
        new Getter(ANVIL_EVENT,"getIngredientInput","getRight",ITEM_STACK),
        new Getter(ANVIL_EVENT,"getItemResult","getOutput",ITEM_STACK));
    private static boolean mustReceiveCanceled(Gate gate){return gate.craft||gate==ANVIL;}
    private static final String BUS="net.minecraftforge.common.MinecraftForge";
    private static final String I_BUS="net.minecraftforge.eventbus.api.IEventBus";

    record Span(String path,String sha,int start,int end,String before,String after) {}
    record Observation(String path,long line,String subscriber,boolean admitted,String reason,int getterCount,List<String> getterKeys,List<Span> edits) {}
    private record Handler(HistoricJavaAttribution.Unit u,TreePath path,MethodTree tree,ExecutableElement method,
                           VariableElement event,Gate gate,String id) {}
    private record Site(MemberSelectTree select,Getter getter) {}

    static List<Observation> inspect(List<HistoricJavaAttribution.Unit> units,boolean target) {
        return inspect(units,target,List.of(CRAFT));
    }
    static List<Observation> inspectDamage(List<HistoricJavaAttribution.Unit> units,boolean target) {
        return inspect(units,target,List.of(ATTACK_GATE,HURT_GATE));
    }
    static List<Observation> inspectAnvil(List<HistoricJavaAttribution.Unit> units,boolean target) {
        return inspect(units,target,List.of(ANVIL));
    }
    static List<Observation> inspectFinalDamage(List<HistoricJavaAttribution.Unit> units,boolean target){
        return inspect(units,target,List.of(FINAL_DAMAGE_GATE));
    }
    private record SiteKey(String file,long position) {}
    private static Getter boundGetter(HistoricJavaAttribution.Unit u,ExecutableElement x,Gate gate,boolean target){
        if(x.getModifiers().contains(Modifier.STATIC)||!x.getParameters().isEmpty())return null;
        var actor=new Getter(gate.owner,gate.oldGetter,"getEntity",gate.actor);
        if(matches(u,x,actor,target))return actor;
        if(gate==ANVIL)for(var entry:ANVIL_STACKS)if(matches(u,x,entry,target))return entry;
        return null;
    }
    private static boolean matches(HistoricJavaAttribution.Unit u,ExecutableElement x,Getter entry,boolean target){
        return owns(u,x,entry.owner)&&x.getSimpleName().contentEquals(target?entry.target:entry.source)&&
            isType(u,x.getReturnType(),entry.type);
    }
    private static List<Observation> inspect(List<HistoricJavaAttribution.Unit> units,boolean target,List<Gate> gates) {
        var handlers=new HashMap<ExecutableElement,Handler>();
        var references=new HashMap<ExecutableElement,List<TreePath>>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethod(MethodTree t,Void v){
                if(t.getBody()!=null&&u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m &&
                    m.getParameters().size()==1 && m.getEnclosingElement() instanceof TypeElement owner && !owner.getQualifiedName().isEmpty()){
                    var event=m.getParameters().get(0);
                    for(var gate:gates)if((!gate.craft||m.getReturnType().getKind()==TypeKind.VOID)&&isType(u,event.asType(),gate.event))
                        handlers.put(m,new Handler(u,getCurrentPath(),t,m,event,gate,
                            owner.getQualifiedName()+"#"+m.getSimpleName()+"("+gate.event+")"));
                }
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
        var identified=new HashSet<SiteKey>();
        for(var h:handlers.values()){
            var u=h.u;
            var bodyPath=new TreePath(h.path,h.tree.getBody());
            var sites=new ArrayList<Site>();
            var invalid=new ArrayList<String>();
            new TreePathScanner<Void,Void>(){
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    var p=getCurrentPath();var member=p.getParentPath();var parent=member.getParentPath();
                    if(h.event.equals(u.trees().getElement(p))){
                        if(!h.gate.craft) for(var q=parent;q!=null&&q!=bodyPath;q=q.getParentPath())
                            if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)
                                invalid.add("Native event is deferred past the callback");
                        if(!(member.getLeaf() instanceof MemberSelectTree sel)||sel.getExpression()!=t||
                           !(parent.getLeaf() instanceof MethodInvocationTree call)||call.getMethodSelect()!=sel||
                           !call.getTypeArguments().isEmpty()||
                           !(u.trees().getElement(member) instanceof ExecutableElement m)){
                            invalid.add("Native event escapes direct accessor custody");
                        }else{
                            var getter=call.getArguments().isEmpty()?boundGetter(u,m,h.gate,target):null;
                            if(getter!=null){
                                for(var q=parent;q!=null&&q!=bodyPath;q=q.getParentPath())
                                    if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)
                                        invalid.add("Native getter is deferred past the callback");
                                sites.add(new Site(sel,getter));
                                if(h.gate==FINAL_DAMAGE_GATE)identified.add(key(u,sel));
                            }else if(!side(u,m,h.gate,call.getArguments().size())){
                                invalid.add("Native event observes foreign or unproved API");
                            }
                        }
                    }
                    return super.visitIdentifier(t,v);
                }
            }.scan(bodyPath,null);
            if(sites.isEmpty())continue;
            var line=u.tree().getLineMap().getLineNumber(u.trees().getSourcePositions().getStartPosition(u.tree(),h.tree));
            var refs=references.getOrDefault(h.method,List.of());
            var reason=invalid.isEmpty()?null:invalid.get(0);
            if(reason==null&&!exactGuard(h,bodyPath))reason="Missing existing exact native "+h.gate.event.substring(h.gate.event.lastIndexOf('.')+1)+" gate";
            if(reason==null&&(!h.method.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))||
                             h.method.getReturnType().getKind()!=TypeKind.VOID||refs.size()!=1||!registered(h,refs.get(0))))
                reason=mustReceiveCanceled(h.gate)?"No closed native Forge callback with existing receiveCanceled=true":
                    "No closed native Forge callback with literal receiveCanceled";
            var spans=new ArrayList<Span>();
            if(reason==null&&!target){
                for(var site:sites){
                    var end=(int)u.trees().getSourcePositions().getEndPosition(u.tree(),site.select);
                    var getter=site.getter;
                    int start=end-getter.source.length();
                    if(start<0||end>u.source().length()||!u.source().substring(start,end).equals(getter.source)){
                        reason="Exact original native getter span unavailable";break;
                    }
                    spans.add(new Span(u.relativePath(),u.sourceSha(),start,end,getter.source,getter.target));
                }
            }
            out.add(new Observation(u.relativePath(),line,h.id,reason==null,reason==null?
                (h.gate.craft?"Exact stock Craft actor getter":h.gate==ANVIL?"Exact native Anvil repair getter":"Exact native damage-stage actor getter"):reason,
                                    reason==null?sites.size():0,reason==null?sites.stream().map(x->x.getter.source).toList():List.of(),
                                    reason==null?List.copyOf(spans):List.of()));
        }
        if(!target&&gates.equals(List.of(FINAL_DAMAGE_GATE)))markUnownedFinalDamage(units,identified,out);
        out.sort(Comparator.comparing(Observation::path).thenComparingLong(Observation::line).thenComparing(Observation::subscriber));
        return List.copyOf(out);
    }

    private static SiteKey key(HistoricJavaAttribution.Unit u,Tree tree){
        return new SiteKey(u.relativePath(),u.trees().getSourcePositions().getStartPosition(u.tree(),tree));
    }
    private static void markUnownedFinalDamage(List<HistoricJavaAttribution.Unit> units,Set<SiteKey> identified,List<Observation> out){
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void unused){
                if(t.getArguments().isEmpty()&&t.getMethodSelect() instanceof MemberSelectTree s&&
                    s.getIdentifier().contentEquals("getEntityLiving")){
                    var p=new TreePath(getCurrentPath(),s);
                    mark(u.trees().getTypeMirror(new TreePath(p,s.getExpression())),s);
                } else if(t.getArguments().isEmpty()&&t.getMethodSelect() instanceof IdentifierTree s&&
                    s.getName().contentEquals("getEntityLiving")){
                    for(var p=getCurrentPath().getParentPath();p!=null;p=p.getParentPath())
                        if(p.getLeaf() instanceof ClassTree){
                            var receiver=u.trees().getElement(p);
                            if(receiver instanceof TypeElement owner)mark(owner.asType(),s);
                            break;
                        }
                }
                return super.visitMethodInvocation(t,unused);
            }
            @Override public Void visitMemberReference(MemberReferenceTree t,Void unused){
                if(t.getName().contentEquals("getEntityLiving"))
                    mark(u.trees().getTypeMirror(new TreePath(getCurrentPath(),t.getQualifierExpression())),t);
                return super.visitMemberReference(t,unused);
            }
            void mark(TypeMirror type,Tree site){
                var authority=u.elements().getTypeElement(FINAL_DAMAGE);
                if(authority==null||type==null||type.getKind()==TypeKind.ERROR||
                    !isType(u,authority.asType(),FINAL_DAMAGE)||!u.types().isSubtype(type,authority.asType())||
                    identified.contains(key(u,site)))return;
                var key=key(u,site);
                if(!identified.add(key))return;
                var line=u.tree().getLineMap().getLineNumber(key.position);
                out.add(new Observation(key.file,line,"unowned-final-damage-site",false,
                    "Historical final damage getter escapes the guarded private native callback scope",0,List.of(),List.of()));
            }
        }.scan(u.tree(),null);
    }
    private static boolean side(HistoricJavaAttribution.Unit u,ExecutableElement m,Gate g,int argc) {
        if(m.getParameters().size()!=argc||m.getModifiers().contains(Modifier.STATIC))return false;
        var n=m.getSimpleName().toString();
        var kind=m.getReturnType().getKind();
        if(argc==0&&owns(u,m,"java.lang.Object")&&n.equals("getClass")&&m.getModifiers().contains(Modifier.FINAL))return true;
        if(g.craft)return argc==0&&owns(u,m,g.event)&&(
            n.equals("getCrafting")&&isType(u,m.getReturnType(),"net.minecraft.world.item.ItemStack")||
            n.equals("getInventory")&&isType(u,m.getReturnType(),"net.minecraft.world.Container"));
        if(g==ANVIL)return owns(u,m,ANVIL_EVENT)&&(
            argc==0&&n.equals("getBreakChance")&&kind==TypeKind.FLOAT||
            argc==1&&n.equals("setBreakChance")&&kind==TypeKind.VOID&&m.getParameters().get(0).asType().getKind()==TypeKind.FLOAT);
        if(owns(u,m,g.event)){
            if(argc==0)return n.equals("getAmount")&&kind==TypeKind.FLOAT||n.equals("getSource")&&
                isType(u,m.getReturnType(),"net.minecraft.world.damagesource.DamageSource");
            return (g.event.equals(HURT)||g==FINAL_DAMAGE_GATE)&&argc==1&&n.equals("setAmount")&&kind==TypeKind.VOID&&
                m.getParameters().get(0).asType().getKind()==TypeKind.FLOAT;
        }
        if(!owns(u,m,RESULT_EVENT))return false;
        if(argc==0)return kind==TypeKind.BOOLEAN&&(n.equals("isCancelable")||n.equals("isCanceled"));
        return argc==1&&n.equals("setCanceled")&&kind==TypeKind.VOID&&m.getParameters().get(0).asType().getKind()==TypeKind.BOOLEAN;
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
            isType(u,u.trees().getTypeMirror(new TreePath(rp,literal.getExpression())),h.gate.event);
    }
    private static boolean registered(Handler h,TreePath ref) {
        var p=ref.getParentPath();
        if(!(ref.getLeaf() instanceof MemberReferenceTree mr)||mr.getMode()!=MemberReferenceTree.ReferenceMode.INVOKE||
           p==null||!(p.getLeaf() instanceof MethodInvocationTree call)||call.getArguments().size()!=4||
           call.getArguments().get(3)!=mr||!(call.getArguments().get(1) instanceof LiteralTree l)||
           !(l.getValue() instanceof Boolean)||(mustReceiveCanceled(h.gate)&&!Boolean.TRUE.equals(l.getValue()))||!(call.getArguments().get(2) instanceof MemberSelectTree literal)||
           !literal.getIdentifier().contentEquals("class")||!(call.getMethodSelect() instanceof MemberSelectTree sel))return false;
        var u=h.u;var access=new TreePath(p,sel);
        if(!(u.trees().getElement(access) instanceof ExecutableElement m)||!owns(u,m,I_BUS)||
           !m.getSimpleName().contentEquals("addListener"))return false;
        var receiver=new TreePath(access,sel.getExpression());
        return u.trees().getElement(receiver) instanceof VariableElement owner&&owns(u,owner,BUS)&&
            owner.getSimpleName().contentEquals("EVENT_BUS")&&owner.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&
            isType(u,u.trees().getTypeMirror(new TreePath(new TreePath(p,literal),literal.getExpression())),h.gate.event);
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
