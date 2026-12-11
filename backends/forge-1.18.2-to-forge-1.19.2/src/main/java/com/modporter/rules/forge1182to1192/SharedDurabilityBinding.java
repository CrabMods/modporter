package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;

/** Old native no-player calls on closed method-local stock state only, not virtual/dynamic item adaptation. */
final class SharedDurabilityBinding {
    static final String STACK="net.minecraft.world.item.ItemStack";
    static final String ITEMS="net.minecraft.world.item.Items";
    static final String RANDOM="java.util.Random";
    static final String SHARED="com.modporter.compat.forge1192.durability.LegacyItemDamage";
    static final String PLAYER="net.minecraft.server.level.ServerPlayer";
    static final Set<String> VERIFIED_STOCK=Set.of("DIAMOND_PICKAXE","IRON_PICKAXE","IRON_HELMET");
    record Site(String path,int start,int end,String before,String replacement,String stack,String amount,String random,String player) {}

    static List<Site> prove(List<HistoricJavaAttribution.Unit> units, boolean modern) {
        var hits=new ArrayList<Site>();
        for(var u:units){
            var owner=u.elements().getTypeElement(modern?SHARED:STACK);
            checked(owner!=null && u.trees().getPath(owner)==null,"Missing binary durability owner");
            new TreePathScanner<Void,Void>(){
                @Override public Void visitMethodInvocation(MethodInvocationTree q,Void unused){
                    var current=getCurrentPath();
                    if(!(u.trees().getElement(current) instanceof ExecutableElement e)
                        || !owner.equals(e.getEnclosingElement()) || !e.getSimpleName().contentEquals("hurt")
                        || !signature(e,modern?List.of(STACK,"int",RANDOM,"java.lang.Void"):List.of("int",RANDOM,PLAYER)))
                        return super.visitMethodInvocation(q,unused);
                    checked(e.getModifiers().contains(Modifier.STATIC)==modern && e.getReturnType().toString().equals("boolean"),"Different durability ABI");
                    checked(q.getMethodSelect() instanceof MemberSelectTree && q.getTypeArguments().isEmpty(),"Unsupported durability invocation");
                    var select=(MemberSelectTree)q.getMethodSelect();
                    var amounts=q.getArguments();
                    checked(amounts.size()==(modern?4:3),"Unsupported durability argument arity");
                    var sel=new TreePath(current,select);
                    var receiver=modern?amounts.get(0):select.getExpression();
                    var amount=amounts.get(modern?1:0);
                    var random=amounts.get(modern?2:1);
                    var player=amounts.get(modern?3:2);
                    checked(player.getKind()==Tree.Kind.NULL_LITERAL,"Native player argument was not literal null");
                    if(modern) checked(owner.equals(u.trees().getElement(new TreePath(sel,select.getExpression()))),
                                      "Target helper qualifier is not the binary type");
                    checked(receiver instanceof IdentifierTree && random instanceof IdentifierTree,"Stack or RNG is not a plain local");
                    var st=u.trees().getElement(new TreePath(modern?current:sel,receiver));
                    var rn=u.trees().getElement(new TreePath(current,random));
                    var root=current.getParentPath();
                    checked(root!=null && root.getLeaf() instanceof ReturnTree && ((ReturnTree)root.getLeaf()).getExpression()==q,
                            "Durability must be direct terminal return");
                    var block=root.getParentPath();
                    var method=block==null?null:block.getParentPath();
                    checked(block!=null && block.getLeaf() instanceof BlockTree && method!=null &&
                            method.getLeaf() instanceof MethodTree && ((MethodTree)method.getLeaf()).getBody()==block.getLeaf(),
                            "Durability must be in the method top-level body");
                    var body=(BlockTree)block.getLeaf();
                    checked(body.getStatements().get(body.getStatements().size()-1)==root.getLeaf(),"Durability return is not terminal");
                    checkLocals(u,block,body,st,rn,receiver,random);
                    int start=start(u,select),end=end(u,select);
                    var before=u.source().substring(start,end);
                    String str=take(u,receiver), rnd=take(u,random);
                    if(!modern)checked(before.equals(str+".hurt"),"Nonliteral durability selector tokens");
                    String replacement=modern?"":SHARED+".hurt("+str+", ";
                    // Include only original opening parenthesis; preserve comments and spacing after it.
                    int spanEnd=end;
                    if(!modern){
                        while(spanEnd<u.source().length() && " \t\n\r".indexOf(u.source().charAt(spanEnd))>=0)spanEnd++;
                        checked(spanEnd<u.source().length() && u.source().charAt(spanEnd)=='(',"Unsupported opening call separator");
                        spanEnd++;
                    }
                    hits.add(new Site(u.relativePath(),start,spanEnd,u.source().substring(start,spanEnd),replacement,str,take(u,amount),rnd,take(u,player)));
                    return super.visitMethodInvocation(q,unused);
                }
                @Override public Void visitMemberReference(MemberReferenceTree ref,Void unused){
                    if(u.trees().getElement(getCurrentPath()) instanceof ExecutableElement e && owner.equals(e.getEnclosingElement())
                       && e.getSimpleName().contentEquals("hurt") &&
                       signature(e,modern?List.of(STACK,"int",RANDOM,"java.lang.Void"):List.of("int",RANDOM,PLAYER)))
                        throw new IllegalArgumentException("Durability method reference is not eligible");
                    return super.visitMemberReference(ref,unused);
                }
            }.scan(u.tree(),null);
        }
        return List.copyOf(hits);
    }

    private static void checkLocals(HistoricJavaAttribution.Unit u,TreePath block,BlockTree body,Element stack,Element random,
                                    ExpressionTree directStack,ExpressionTree directRandom){
        checked(local(stack,STACK) && local(random,RANDOM),"Stock stack and RNG must be explicitly final locals");
        var allowedStack=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
        allowedStack.add(directStack);
        boolean seenStack=false,seenRandom=false;
        for(StatementTree statement:body.getStatements()){
            var p=new TreePath(block,statement);
            if(statement instanceof VariableTree v){
                var e=u.trees().getElement(p);
                if(Objects.equals(e,stack)){
                    var init=constructor(u,p,v.getInitializer(),STACK);
                    var maker=(NewClassTree)init.getLeaf();
                    checked(maker.getArguments().size()==1,"Stack constructor must be the verified stock single-item overload");
                    var ctor=(ExecutableElement)u.trees().getElement(init);
                    checked(signature(ctor,List.of("net.minecraft.world.level.ItemLike")),"Different native stock stack constructor");
                    var item=maker.getArguments().get(0);
                    checked(stockItem(u,new TreePath(init,item)),"Stack item was not among verified native stock materials");
                    seenStack=true;
                } else if(Objects.equals(e,random)){
                    var init=constructor(u,p,v.getInitializer(),RANDOM);
                    var ctor=(ExecutableElement)u.trees().getElement(init);
                    checked(signature(ctor,List.of("long")),"Random must be directly seeded by the exact JDK constructor");
                    seenRandom=true;
                }
            } else if(statement instanceof ExpressionStatementTree exec && exec.getExpression() instanceof MethodInvocationTree m &&
                m.getMethodSelect() instanceof MemberSelectTree select){
                var mp=new TreePath(p,m);
                var receiver=new TreePath(new TreePath(mp,select),select.getExpression());
                if(Objects.equals(u.trees().getElement(receiver),stack) &&
                    u.trees().getElement(mp) instanceof ExecutableElement enchant &&
                    exactBinary(u,enchant.getEnclosingElement(),STACK) &&
                    enchant.getSimpleName().contentEquals("enchant") &&
                    signature(enchant,List.of("net.minecraft.world.item.enchantment.Enchantment","int")) &&
                    m.getArguments().size()==2 &&
                    u.trees().getElement(new TreePath(mp,m.getArguments().get(0))) instanceof VariableElement field &&
                    exactBinary(u,field.getEnclosingElement(),"net.minecraft.world.item.enchantment.Enchantments") &&
                    field.getSimpleName().contentEquals("UNBREAKING"))
                    allowedStack.add(select.getExpression());
            }
        }
        checked(seenStack && seenRandom,"Local native allocations not found");
        new TreePathScanner<Void,Void>(){
            @Override public Void visitIdentifier(IdentifierTree id,Void arg){
                var bound=u.trees().getElement(getCurrentPath());
                checked(!Objects.equals(bound,stack) || allowedStack.contains(id),"Mutable durability stack escaped the proved native calls");
                checked(!Objects.equals(bound,random) || id==directRandom,"Caller RNG escaped the proved native call");
                return super.visitIdentifier(id,arg);
            }
        }.scan(block,null);
    }
    private static TreePath constructor(HistoricJavaAttribution.Unit u,TreePath variable,ExpressionTree init,String owner){
        checked(init instanceof NewClassTree n && n.getClassBody()==null && n.getEnclosingExpression()==null,
                "Durability input is not a plain allocation");
        var path=new TreePath(variable,init);
        checked(u.trees().getElement(path) instanceof ExecutableElement ctor &&
            ctor.getKind()==ElementKind.CONSTRUCTOR && exactBinary(u,ctor.getEnclosingElement(),owner),"Foreign or overridden durability allocation");
        return path;
    }
    private static boolean stockItem(HistoricJavaAttribution.Unit u,TreePath path){
        if(!(path.getLeaf() instanceof MemberSelectTree s) || !(u.trees().getElement(path) instanceof VariableElement v)
            || !v.getModifiers().containsAll(Set.of(Modifier.FINAL,Modifier.STATIC)) ||
            !exactBinary(u,v.getEnclosingElement(),ITEMS) ||
            !Objects.equals(v.getEnclosingElement(),u.trees().getElement(new TreePath(path,s.getExpression()))))
            return false;
        return VERIFIED_STOCK.contains(v.getSimpleName().toString());
    }
    private static boolean local(Element e,String type){
        return e instanceof VariableElement v && v.getKind()==ElementKind.LOCAL_VARIABLE &&
            v.getModifiers().contains(Modifier.FINAL) && v.asType().toString().equals(type);
    }
    private static boolean signature(ExecutableElement e,List<String> params){
        return e.getParameters().stream().map(p->p.asType().toString()).toList().equals(params);
    }
    private static boolean exactBinary(HistoricJavaAttribution.Unit u,Element e,String name){
        return e instanceof TypeElement t && t.getQualifiedName().contentEquals(name) && u.trees().getPath(t)==null;
    }
    private static int start(HistoricJavaAttribution.Unit u,Tree t){return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(),t));}
    private static int end(HistoricJavaAttribution.Unit u,Tree t){return Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),t));}
    private static String take(HistoricJavaAttribution.Unit u,Tree t){int a=start(u,t), b=end(u,t);checked(a>=0&&b>a,"Missing exact durability source span");return u.source().substring(a,b);}
    private static void checked(boolean result,String detail){if(!result)throw new IllegalArgumentException(detail);}
}
