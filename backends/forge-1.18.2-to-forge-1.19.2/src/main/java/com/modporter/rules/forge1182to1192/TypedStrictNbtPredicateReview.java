package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Closed native NBT predicate scope; no recipe, serializer or ingredient object escapes. */
final class TypedStrictNbtPredicateReview {
    private static final String OLD="net.minecraftforge.common.crafting.NBTIngredient";
    private static final String NEXT="net.minecraftforge.common.crafting.StrictNBTIngredient";
    private static final String STACK="net.minecraft.world.item.ItemStack";
    private static final String ITEM="net.minecraft.world.item.Item";
    private static final String ITEMS="net.minecraft.world.item.Items";
    private static final String ITEM_LIKE="net.minecraft.world.level.ItemLike";

    record Edit(int start,int end,String before,String after) {}
    record Finding(String path,String sha,int line,int sites,List<Edit> edits,String hold) {
        boolean accepted(){return hold==null && sites>0;}
    }

    static List<Finding> inspect(List<HistoricJavaAttribution.Unit> units,boolean target) {
        var findings=new ArrayList<Finding>();
        for (var u:units) {
            var scope=target?NEXT:OLD;
            var testSites=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var nominal=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();
            boolean[] bad={false};
            int[] firstBad={Integer.MAX_VALUE};
            new TreePathScanner<Void,Void>() {
                @Override public Void visitMemberSelect(MemberSelectTree t,Void x) {
                    collect(t);
                    return super.visitMemberSelect(t,x);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void x) {
                    collect(t);
                    return super.visitIdentifier(t,x);
                }
                void collect(Tree t) {
                    if (!(u.trees().getElement(getCurrentPath()) instanceof TypeElement e) ||
                        !e.getQualifiedName().contentEquals(scope) || u.trees().getPath(e)!=null) return;
                    nominal.add(t);
                    if(getCurrentPath().getParentPath().getLeaf() instanceof ImportTree i &&
                        !i.isStatic() && i.getQualifiedIdentifier()==t) {
                        testSites.add(t);add(t);return;
                    }
                    var p=getCurrentPath();
                    if (trySite(t,p)) {
                        testSites.add(t);add(t);
                    } else markRefused(t);
                }
                boolean trySite(Tree t,TreePath p) {
                    var s=p.getParentPath();var f=s.getParentPath();
                    if(f==null || !(s.getLeaf() instanceof MemberSelectTree m)||m.getExpression()!=t ||
                        !(f.getLeaf() instanceof MethodInvocationTree factory)||factory.getMethodSelect()!=m ||
                        factory.getArguments().size()!=1 || !factory.getTypeArguments().isEmpty() ||
                        !nativeMethod(u,s,scope,"of",true,scope,STACK) ||
                        !stock(u,f,factory.getArguments().get(0))) return false;
                    var ps=f.getParentPath();var inv=ps.getParentPath();
                    return inv!=null&&ps.getLeaf() instanceof MemberSelectTree test&&test.getExpression()==factory&&
                        inv.getLeaf() instanceof MethodInvocationTree predicate&&predicate.getMethodSelect()==test&&
                        predicate.getArguments().size()==1&&predicate.getTypeArguments().isEmpty()&&
                        nativeMethod(u,ps,scope,"test",false,"boolean",STACK)&&
                        stock(u,inv,predicate.getArguments().get(0));
                }
                void markRefused(Tree t) {
                    bad[0]=true;
                    int line=line(u,t);
                    firstBad[0]=Math.min(firstBad[0],line);
                }
                void add(Tree t) {
                    if(target)return;
                    var longEnd=u.trees().getSourcePositions().getEndPosition(u.tree(),t);
                    var old=OLD.substring(OLD.lastIndexOf('.')+1);
                    var next=NEXT.substring(NEXT.lastIndexOf('.')+1);
                    if(longEnd<old.length()||longEnd>u.source().length() ||
                        !u.source().substring((int)longEnd-old.length(),(int)longEnd).equals(old)){
                        markRefused(t);return;
                    }
                    int end=(int)longEnd;
                    edits.add(new Edit(end-old.length(),end,old,next));
                }
            }.scan(u.tree(),null);
            if(nominal.isEmpty())continue;
            int imports=0;
            for(var imp:u.tree().getImports())if(testSites.contains(imp.getQualifiedIdentifier()))imports++;
            int count=testSites.size()-imports;
            boolean accepted=!bad[0]&&testSites.size()==nominal.size()&&count>0;
            int at=firstBad[0]==Integer.MAX_VALUE?nominal.stream().mapToInt(t->line(u,t)).min().orElseThrow():firstBad[0];
            findings.add(new Finding(u.relativePath(),u.sourceSha(),at,count,accepted?List.copyOf(edits):List.of(),
                accepted?null:"unproved strict ingredient nominal use, escape, or non-stock immediate predicate"));
        }
        return List.copyOf(findings);
    }

    private static int line(HistoricJavaAttribution.Unit u,Tree t) {
        long at=u.trees().getSourcePositions().getStartPosition(u.tree(),t);
        return at<0?1:Math.toIntExact(u.tree().getLineMap().getLineNumber(at));
    }

    private static boolean stock(HistoricJavaAttribution.Unit u,TreePath parent,ExpressionTree expression) {
        if(expression instanceof IdentifierTree)
            return preparedLocal(u,parent,expression);
        return allocation(u,parent,expression);
    }

    private static boolean preparedLocal(HistoricJavaAttribution.Unit u,TreePath caller,ExpressionTree read) {
        var address=new TreePath(caller,read);
        if(!(u.trees().getElement(address) instanceof VariableElement local)||local.getKind()!=ElementKind.LOCAL_VARIABLE||
            !named(u,local.asType(),STACK))return false;
        var declaration=u.trees().getPath(local);
        if(declaration==null||!(declaration.getLeaf() instanceof VariableTree variable)||
            !(declaration.getParentPath().getLeaf() instanceof BlockTree block)||
            !allocation(u,declaration,variable.getInitializer()))return false;
        var blockPath=declaration.getParentPath();
        Tree statement=directBlockChild(address,blockPath);
        var statements=block.getStatements();
        int end=statements.indexOf(statement),start=statements.indexOf(variable);
        if(start<0||end<=start||!(statement instanceof ReturnTree returned))return false;
        var outer=caller.getParentPath().getParentPath();
        if(returned.getExpression()!=caller.getLeaf() &&
            (outer==null||returned.getExpression()!=outer.getLeaf()))return false;
        boolean[] safe={true};
        int[] mutations={0};
        new TreePathScanner<Void,Void>() {
            @Override public Void visitIdentifier(IdentifierTree id,Void unused) {
                if(read==id||!local.equals(u.trees().getElement(getCurrentPath())))return super.visitIdentifier(id,unused);
                var p=getCurrentPath().getParentPath();
                var call=p.getParentPath();
                var expr=call==null?null:call.getParentPath();
                if(!(p.getLeaf() instanceof MemberSelectTree member)||member.getExpression()!=id||call==null||
                    !(call.getLeaf() instanceof MethodInvocationTree invocation)||invocation.getMethodSelect()!=member||
                    invocation.getArguments().size()!=1||!invocation.getTypeArguments().isEmpty()||expr==null||
                    !(expr.getLeaf() instanceof ExpressionStatementTree e)||e.getExpression()!=invocation||
                    expr.getParentPath().getLeaf()!=block||statements.indexOf(e)<=start||statements.indexOf(e)>=end||
                    !preparedMutation(u,p)){
                    safe[0]=false;
                } else mutations[0]++;
                return super.visitIdentifier(id,unused);
            }
        }.scan(blockPath,null);
        return safe[0]&&mutations[0]>0;
    }

    private static Tree directBlockChild(TreePath p,TreePath block) {
        for(var x=p;x.getParentPath()!=null;x=x.getParentPath())
            if(x.getParentPath().getLeaf()==block.getLeaf())return x.getLeaf();
        return null;
    }

    private static boolean preparedMutation(HistoricJavaAttribution.Unit u,TreePath p) {
        if(!(u.trees().getElement(p) instanceof ExecutableElement x)||!owner(u,x,STACK)||
            x.getModifiers().contains(Modifier.STATIC)||x.getReturnType().getKind()!=TypeKind.VOID||
            x.getParameters().size()!=1)return false;
        var arg=x.getParameters().get(0).asType();
        return x.getSimpleName().contentEquals("setTag")&&named(u,arg,"net.minecraft.nbt.CompoundTag")||
            x.getSimpleName().contentEquals("setDamageValue")&&arg.getKind()==TypeKind.INT;
    }

    private static boolean allocation(HistoricJavaAttribution.Unit u,TreePath parent,ExpressionTree expression) {
        if(!(expression instanceof NewClassTree alloc) || alloc.getClassBody()!=null || alloc.getEnclosingExpression()!=null ||
            alloc.getArguments().size()!=1 || !alloc.getTypeArguments().isEmpty())return false;
        var p=new TreePath(parent,expression);
        if(!(u.trees().getElement(p) instanceof ExecutableElement ctor)||ctor.getKind()!=ElementKind.CONSTRUCTOR||
            !owner(u,ctor,STACK)||ctor.getParameters().size()!=1||!named(u,ctor.getParameters().get(0).asType(),ITEM_LIKE))return false;
        var arg=new TreePath(p,alloc.getArguments().get(0));
        if(arg.getLeaf() instanceof MemberSelectTree select) {
            if(!(u.trees().getElement(new TreePath(arg,select.getExpression())) instanceof TypeElement owner) ||
                !owner.getQualifiedName().contentEquals(ITEMS)||u.trees().getPath(owner)!=null)return false;
        } else if(!(arg.getLeaf() instanceof IdentifierTree)) return false;
        return u.trees().getElement(arg) instanceof VariableElement field&&field.getKind()==ElementKind.FIELD&&
            field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))&&owner(u,field,ITEMS)&&
            named(u,field.asType(),ITEM);
    }

    private static boolean nativeMethod(HistoricJavaAttribution.Unit u,TreePath expression,String owner,
                                        String name,boolean isStatic,String result,String arg){
        return u.trees().getElement(expression) instanceof ExecutableElement x&&
            owner(u,x,owner)&&x.getSimpleName().contentEquals(name)&&x.getModifiers().contains(Modifier.STATIC)==isStatic&&
            x.getParameters().size()==1&&named(u,x.getParameters().get(0).asType(),arg)&&
            (result.equals("boolean")?x.getReturnType().getKind()==TypeKind.BOOLEAN:named(u,x.getReturnType(),result));
    }
    private static boolean owner(HistoricJavaAttribution.Unit u,Element x,String name) {
        return x.getEnclosingElement() instanceof TypeElement t&&t.getQualifiedName().contentEquals(name)&&u.trees().getPath(t)==null;
    }
    private static boolean named(HistoricJavaAttribution.Unit u,TypeMirror type,String name) {
        return type instanceof DeclaredType d&&d.asElement() instanceof TypeElement t&&t.getQualifiedName().contentEquals(name)&&u.trees().getPath(t)==null;
    }
}
