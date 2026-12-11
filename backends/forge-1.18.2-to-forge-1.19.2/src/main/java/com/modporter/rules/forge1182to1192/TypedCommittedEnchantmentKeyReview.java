package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Original source classification. No edits are made by this planner. */
final class TypedCommittedEnchantmentKeyReview {
    private static final String REG="net.minecraft.core.Registry";
    private static final String ENCH="net.minecraft.world.item.enchantment.Enchantment";
    private static final String KEY="net.minecraft.resources.ResourceLocation";
    private static final String SETUP="net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent";
    private static final String DEFER="net.minecraftforge.fml.event.lifecycle.ParallelDispatchEvent";
    private static final String CONTEXT="net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext";
    private static final String BUS="net.minecraftforge.eventbus.api.IEventBus";
    private static final String MOD="net.minecraftforge.fml.common.Mod";
    private static final Set<String> OLD_ENTRY=Set.of("net.minecraftforge.registries.ForgeRegistryEntry",
        "net.minecraftforge.registries.IForgeRegistryEntry");

    record Span(int start,int end,String before,String after) {}
    record Site(String file,String sha,int line,boolean qualified,String reason,Span proposal) {}

    static List<Site> inspect(List<HistoricJavaAttribution.Unit> units,boolean target) {
        var result=new ArrayList<Site>();
        for(var u:units)new TreePathScanner<Void,Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void unused) {
                if(!(call.getMethodSelect() instanceof MemberSelectTree selector)||
                    !selector.getIdentifier().contentEquals(target?"getKey":"getRegistryName"))
                    return super.visitMethodInvocation(call,unused);
                var actual=u.trees().getElement(new TreePath(getCurrentPath(),selector));
                if(!(actual instanceof ExecutableElement access)||!nativeType(u,access.getReturnType(),KEY))
                    return super.visitMethodInvocation(call,unused);
                ExpressionTree receiver;
                if(!target&&is(u,access,OLD_ENTRY,"getRegistryName",0)&&call.getArguments().isEmpty())
                    receiver=selector.getExpression();
                else if(target&&is(u,access,Set.of(REG),"getKey",1)&&call.getArguments().size()==1&&stock(u,selector.getExpression()))
                    receiver=call.getArguments().get(0);
                else return super.visitMethodInvocation(call,unused);
                if(!nativeType(u,type(u,receiver),ENCH))return super.visitMethodInvocation(call,unused);
                String reason=qualify(u,getCurrentPath(),call,receiver);
                Span span=null;
                int start=pos(u,call,false);
                int end=pos(u,call,true);
                int receiverEnd=pos(u,receiver,true);
                if(!target&&reason==null) {
                    if(start<0||end>u.source().length()||receiverEnd<=start||end<=receiverEnd||
                        !u.source().substring(receiverEnd,end).equals(".getRegistryName()"))
                        reason="noncanonical source token range";
                    else span=new Span(start,end,u.source().substring(start,end),
                        REG+".ENCHANTMENT.getKey("+u.source().substring(start,receiverEnd)+")");
                }
                result.add(new Site(u.relativePath(),u.sourceSha(),start<0?0:(int)u.tree().getLineMap().getLineNumber(start),reason==null,
                    reason==null?"committed stock iterator, private MOD setup, constant non-vanilla namespace":reason,span));
                return super.visitMethodInvocation(call,unused);
            }
        }.scan(u.tree(),null);
        return List.copyOf(result);
    }

    private static String qualify(HistoricJavaAttribution.Unit u,TreePath t,MethodInvocationTree key,ExpressionTree receiver) {
        if(!(receiver instanceof IdentifierTree)||!(binding(u,receiver) instanceof VariableElement value))
            return "registry receiver isn't the current attributed direct iterator binding";
        if(t.getParentPath()==null||!(t.getParentPath().getLeaf() instanceof MemberSelectTree read)||read.getExpression()!=key||
           t.getParentPath().getParentPath()==null||
           !(t.getParentPath().getParentPath().getLeaf() instanceof MethodInvocationTree scalar)||scalar.getMethodSelect()!=read||
           !nativeType(u,type(u,scalar),"java.lang.String"))
            return "registry identifier escapes before native scalar consumption";
        var scalarMethod=exec(u,scalar);
        if(!is(u,scalarMethod,Set.of(KEY),"getNamespace",0)) {
            if(is(u,scalarMethod,Set.of(KEY),"getPath",0)&&memberFromStockStream(u,t,value))
                return "stock stream path found, but datagen scheduling and immutable non-vanilla filter aren't closed";
            return "only immediate native namespace predicate has proved phase and domain";
        }
        TreePath loop=t;
        for(;loop!=null&&!(loop.getLeaf() instanceof EnhancedForLoopTree);loop=loop.getParentPath())
            if(loop.getLeaf() instanceof LambdaExpressionTree||loop.getLeaf() instanceof MethodTree||
               loop.getLeaf() instanceof ClassTree)return "no direct stock enhanced-for binding";
        if(loop==null)return "no direct stock enhanced-for binding";
        var body=(EnhancedForLoopTree)loop.getLeaf();
        if(!stock(u,body.getExpression())||!value.equals(binding(u,body.getVariable())))
            return "not iterated directly from the attributed stock enchantment registry";
        StatementTree first=body.getStatement();
        if(first instanceof BlockTree b)first=b.getStatements().isEmpty()?null:b.getStatements().get(0);
        if(!(first instanceof IfTree test)||test.getElseStatement()!=null||
           !(unparen(test.getCondition()) instanceof MethodInvocationTree guard)||
           !is(u,exec(u,guard),Set.of("java.lang.String"),"equals",1)||
           !(guard.getMethodSelect() instanceof MemberSelectTree matching)||matching.getExpression()!=scalar||
           guard.getArguments().size()!=1)
            return "native namespace predicate isn't the first action after obtaining the iterator value";
        if(!nonVanillaNamespace(u,guard.getArguments().get(0)))
            return "namespace guard does not exclude the additional target vanilla entries";
        if(!closedSetup(u,loop))
            return "private MOD common-setup enqueueWork provenance isn't closed";
        for(var scope=u.trees().getScope(t);scope!=null;scope=scope.getEnclosingScope())
            for(Element el:scope.getLocalElements())
                if(el.getSimpleName().contentEquals("net"))return "qualified native Registry emission is shadowed";
        var methodScope=u.trees().getScope(t).getEnclosingClass();
        if(methodScope!=null)for(Element el:u.elements().getAllMembers(methodScope))
            if(el.getSimpleName().contentEquals("net"))return "qualified native Registry emission is shadowed";
        return null;
    }

    private static boolean nonVanillaNamespace(HistoricJavaAttribution.Unit u,ExpressionTree tree) {
        ExpressionTree e=unparen(tree);
        String text=null;
        if(e instanceof LiteralTree t&&t.getValue() instanceof String s)text=s;
        else if(e instanceof IdentifierTree&&binding(u,e) instanceof VariableElement v&&v.getConstantValue() instanceof String s)text=s;
        else if(e instanceof MethodInvocationTree name&&is(u,exec(u,name),Set.of("java.lang.Enum"),"name",0)&&
                  name.getMethodSelect() instanceof MemberSelectTree select&&
                  binding(u,select.getExpression()) instanceof VariableElement constant&&constant.getKind()==ElementKind.ENUM_CONSTANT) {
            // Static enum member load may initialize its class; leave the selector unmodified, including evaluation order.
            if(select.getExpression() instanceof MemberSelectTree constantAccess&&binding(u,constantAccess.getExpression()) instanceof TypeElement)
                text=constant.getSimpleName().toString();
        }
        return text!=null&&text.matches("[a-z0-9_.-]+")&&!text.equals("minecraft");
    }

    private static boolean memberFromStockStream(HistoricJavaAttribution.Unit u,TreePath call,VariableElement v) {
        TreePath boundary=call;
        for(;boundary!=null&&!(boundary.getLeaf() instanceof LambdaExpressionTree);boundary=boundary.getParentPath())
            if(boundary.getLeaf() instanceof MethodTree||boundary.getLeaf() instanceof ClassTree)return false;
        if(boundary==null||boundary.getParentPath()==null)return false;
        var worker=(LambdaExpressionTree)boundary.getLeaf();
        if(worker.getParameters().size()!=1||!v.equals(binding(u,worker.getParameters().get(0)))||
           !(boundary.getParentPath().getLeaf() instanceof MethodInvocationTree terminal)||
           terminal.getArguments().size()!=1||terminal.getArguments().get(0)!=worker||
           !is(u,exec(u,terminal),Set.of("java.util.stream.Stream"),"forEach",1)||
           !(terminal.getMethodSelect() instanceof MemberSelectTree op))return false;
        ExpressionTree feed=op.getExpression();
        if(feed instanceof MethodInvocationTree f&&is(u,exec(u,f),Set.of("java.util.stream.Stream"),"filter",1)&&
            f.getArguments().get(0) instanceof LambdaExpressionTree&&f.getMethodSelect() instanceof MemberSelectTree sel)feed=sel.getExpression();
        return feed instanceof MethodInvocationTree producer&&is(u,exec(u,producer),Set.of(REG),"stream",0)&&
            producer.getMethodSelect() instanceof MemberSelectTree select&&stock(u,select.getExpression());
    }

    private static boolean closedSetup(HistoricJavaAttribution.Unit u,TreePath loop) {
        TreePath b=loop.getParentPath();
        if(b==null||!(b.getLeaf() instanceof BlockTree))return false;
        var binding=b.getParentPath();
        if(binding==null||!(binding.getLeaf() instanceof LambdaExpressionTree job)||!job.getParameters().isEmpty()||
           binding.getParentPath()==null||!(binding.getParentPath().getLeaf() instanceof MethodInvocationTree enqueue)||
           enqueue.getArguments().size()!=1||enqueue.getArguments().get(0)!=job||
           !(enqueue.getMethodSelect() instanceof MemberSelectTree q)||
           !is(u,exec(u,enqueue),Set.of(DEFER),"enqueueWork",1)||
           !(q.getExpression() instanceof IdentifierTree)) return false;
        var statement=binding.getParentPath().getParentPath();
        if(statement==null||!(statement.getLeaf() instanceof ExpressionStatementTree)||
           statement.getParentPath()==null||!(statement.getParentPath().getLeaf() instanceof BlockTree))return false;
        var setup=statement.getParentPath().getParentPath();
        if(setup==null||!(setup.getLeaf() instanceof MethodTree method)||!(binding(u,method) instanceof ExecutableElement symbol)||
           !symbol.getModifiers().contains(Modifier.PRIVATE)||symbol.getModifiers().contains(Modifier.STATIC)||
           symbol.getParameters().size()!=1||!nativeType(u,symbol.getParameters().get(0).asType(),SETUP)||
           !symbol.getParameters().get(0).equals(binding(u,q.getExpression()))||
           isWritten(u,setup,symbol.getParameters().get(0))||
           !(symbol.getEnclosingElement() instanceof TypeElement owner)||!nativeMod(u,owner))return false;
        int[] references={0}, registrations={0};boolean[] hidden={false};
        new TreePathScanner<Void,Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree c,Void a) {
                var actual=u.trees().getElement(new TreePath(getCurrentPath(),c.getMethodSelect()));
                var f=actual instanceof ExecutableElement e?e:null;
                if(symbol.equals(f))references[0]++;
                // This does not authorize a method with observable local reflective routes.
                if(f!=null&&f.getEnclosingElement() instanceof TypeElement t&&Set.of("java.lang.Class","java.lang.invoke.MethodHandles.Lookup").contains(t.getQualifiedName().toString())&&
                   Set.of("getMethod","getDeclaredMethod","getDeclaredMethods","getMethods","findSpecial","findVirtual","unreflect","unreflectSpecial").contains(f.getSimpleName().toString()))
                    hidden[0]=true;
                return super.visitMethodInvocation(c,a);
            }
            @Override public Void visitMemberReference(MemberReferenceTree ref,Void a) {
                if(!symbol.equals(u.trees().getElement(getCurrentPath())))return super.visitMemberReference(ref,a);
                references[0]++;
                var p=getCurrentPath().getParentPath();
                if(ref.getQualifierExpression() instanceof IdentifierTree id&&id.getName().contentEquals("this")&&
                   p!=null&&p.getLeaf() instanceof MethodInvocationTree add&&add.getArguments().size()==1&&add.getArguments().get(0)==ref&&
                   add.getMethodSelect() instanceof MemberSelectTree selector&&
                   is(u,exec(u,add),Set.of(BUS),"addListener",1)&&inModConstructor(u,p,owner)&&
                   ownedModBus(u,selector.getExpression(),p))
                    registrations[0]++;
                return super.visitMemberReference(ref,a);
            }
        }.scan(u.tree(),null);
        return !hidden[0]&&references[0]==1&&registrations[0]==1;
    }

    private static boolean nativeMod(HistoricJavaAttribution.Unit u,TypeElement owner) {
        return owner.getNestingKind()==NestingKind.TOP_LEVEL&&owner.getAnnotationMirrors().stream()
             .anyMatch(ann->nativeType(u,ann.getAnnotationType(),MOD));
    }

    private static boolean inModConstructor(HistoricJavaAttribution.Unit u,TreePath add,TypeElement owner) {
        var p=add.getParentPath();
        if(p==null||!(p.getLeaf() instanceof ExpressionStatementTree))return false;
        var b=p.getParentPath();
        if(b==null||!(b.getLeaf() instanceof BlockTree))return false;
        var m=b.getParentPath();
        return m!=null&&m.getLeaf() instanceof MethodTree tree&&binding(u,tree) instanceof ExecutableElement ctor&&
            ctor.getKind()==ElementKind.CONSTRUCTOR&&ctor.getModifiers().contains(Modifier.PUBLIC)&&
            ctor.getParameters().isEmpty()&&owner.equals(ctor.getEnclosingElement());
    }

    private static boolean ownedModBus(HistoricJavaAttribution.Unit u,ExpressionTree recv,TreePath add) {
        Tree seed=recv;
        if(recv instanceof IdentifierTree&&binding(u,recv) instanceof VariableElement v&&v.getKind()==ElementKind.LOCAL_VARIABLE) {
            var declaration=u.trees().getPath(v);
            if(declaration==null||!(declaration.getLeaf() instanceof VariableTree tree)||
               declaration.getParentPath().getLeaf()!=add.getParentPath().getParentPath().getLeaf()||pos(u,tree,false)>=pos(u,add.getLeaf(),false))
                return false;
            if(isWritten(u,declaration.getParentPath(),v))return false;
            seed=tree.getInitializer();
        }
        return seed instanceof MethodInvocationTree bus&&is(u,exec(u,bus),Set.of(CONTEXT),"getModEventBus",0)&&
            bus.getMethodSelect() instanceof MemberSelectTree from&&from.getExpression() instanceof MethodInvocationTree ctx&&
            is(u,exec(u,ctx),Set.of(CONTEXT),"get",0)&&exec(u,ctx).getModifiers().contains(Modifier.STATIC);
    }

    private static boolean isWritten(HistoricJavaAttribution.Unit u,TreePath scope,VariableElement binding) {
        boolean[] written={false};
        new TreePathScanner<Void,Void>() {
            @Override public Void visitAssignment(AssignmentTree a,Void b){
                if(binding.equals(TypedCommittedEnchantmentKeyReview.binding(u,unparen(a.getVariable()))))written[0]=true;
                return super.visitAssignment(a,b);
            }
            @Override public Void visitCompoundAssignment(CompoundAssignmentTree a,Void b){
                if(binding.equals(TypedCommittedEnchantmentKeyReview.binding(u,unparen(a.getVariable()))))written[0]=true;
                return super.visitCompoundAssignment(a,b);
            }
        }.scan(scope,null);
        return written[0];
    }

    private static boolean stock(HistoricJavaAttribution.Unit u,ExpressionTree tree) {
        if(!(binding(u,tree) instanceof VariableElement field)||field.getKind()!=ElementKind.FIELD||
           !field.getSimpleName().contentEquals("ENCHANTMENT")||!field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))||
           !owner(u,field,REG)||!(field.asType() instanceof DeclaredType type)||
           type.getTypeArguments().size()!=1||!nativeType(u,type.getTypeArguments().get(0),ENCH))return false;
        return tree instanceof IdentifierTree||(tree instanceof MemberSelectTree m&&binding(u,m.getExpression()) instanceof TypeElement);
    }

    private static ExpressionTree unparen(ExpressionTree tree) {
        ExpressionTree expression=tree;
        while(expression instanceof ParenthesizedTree p)expression=p.getExpression();
        return expression;
    }
    private static int pos(HistoricJavaAttribution.Unit u,Tree s,boolean end) {
        return (int)(end?u.trees().getSourcePositions().getEndPosition(u.tree(),s):u.trees().getSourcePositions().getStartPosition(u.tree(),s));
    }
    private static Element binding(HistoricJavaAttribution.Unit u,Tree tree) {
        TreePath p=TreePath.getPath(u.tree(),tree);
        return p==null?null:u.trees().getElement(p);
    }
    private static TypeMirror type(HistoricJavaAttribution.Unit u,Tree tree) {
        TreePath p=TreePath.getPath(u.tree(),tree);
        return p==null?null:u.trees().getTypeMirror(p);
    }
    private static ExecutableElement exec(HistoricJavaAttribution.Unit u,MethodInvocationTree m) {
        return binding(u,m.getMethodSelect()) instanceof ExecutableElement e?e:null;
    }
    private static boolean is(HistoricJavaAttribution.Unit u,ExecutableElement e,Set<String> owners,String n,int argc) {
        return e!=null&&e.getSimpleName().contentEquals(n)&&e.getParameters().size()==argc&&owners.stream().anyMatch(q->owner(u,e,q));
    }
    private static boolean owner(HistoricJavaAttribution.Unit u,Element element,String q) {
        return element.getEnclosingElement() instanceof TypeElement te&&nativeType(u,te.asType(),q);
    }
    private static boolean nativeType(HistoricJavaAttribution.Unit u,TypeMirror type,String q) {
        return type instanceof DeclaredType d&&d.asElement() instanceof TypeElement te&&
            te.getQualifiedName().contentEquals(q)&&u.trees().getPath(te)==null;
    }
}

