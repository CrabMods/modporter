package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;

/** Classifies reads immediately after obtaining the same block from Forge's block registry. */
final class TypedCommittedBlockRoundTrip {
    private static final String BLOCK="net.minecraft.world.level.block.Block";
    private static final String REGISTRIES="net.minecraftforge.registries.ForgeRegistries";
    private static final String REGISTRY="net.minecraftforge.registries.IForgeRegistry";
    private static final String ENTRY="net.minecraftforge.registries.ForgeRegistryEntry";
    private static final String LOCATION="net.minecraft.resources.ResourceLocation";
    private static final String NULL_CHECK="java.util.Objects";
    private static final String KEY="net.minecraft.resources.ResourceKey";

    record Span(int start,int end,String before,String after){}
    record Site(String file,String sha,int line,boolean authorized,String reason,Span span){}

    static List<Site> inspect(List<HistoricJavaAttribution.Unit> units){
        var all=new ArrayList<Site>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
                if(!(call.getMethodSelect() instanceof MemberSelectTree sel)||
                    !member(u,call,ENTRY,"getRegistryName",0)||!exact(u,type(u,sel.getExpression()),BLOCK))
                    return super.visitMethodInvocation(call,v);
                var start=position(u,call,false); var end=position(u,call,true);
                var receiver=sel.getExpression(); int closureEnd=position(u,receiver,true);
                var reason=authorize(u,getCurrentPath(),receiver);
                Span edit=null;
                if(reason==null){
                    if(start<0||end>u.source().length()||closureEnd<=start||end<=closureEnd||
                        !u.source().substring(closureEnd,end).equals(".getRegistryName()")) reason="Unproved source range";
                    else {
                        var original=u.source().substring(start,closureEnd);
                        edit=new Span(start,end,u.source().substring(start,end),
                            REGISTRIES+".BLOCKS.getResourceKey("+ original +").map("+KEY+"::location).orElse(null)");
                    }
                }
                all.add(new Site(u.relativePath(),u.sourceSha(), (int)u.tree().getLineMap().getLineNumber(start),
                    reason==null,reason==null?"exact stock Block after adjacent native forward lookup and class guard":reason,edit));
                return super.visitMethodInvocation(call,v);
            }
        }.scan(u.tree(),null);
        return List.copyOf(all);
    }

    static java.util.Map<String,Integer> emittedBindings(List<HistoricJavaAttribution.Unit> units){
        var result=new java.util.TreeMap<String,Integer>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                if(!member(u,call,"java.util.Optional","orElse",1)||
                    !(call.getArguments().get(0) instanceof LiteralTree absent)||absent.getValue()!=null||
                    !(call.getMethodSelect() instanceof MemberSelectTree end)||
                    !(end.getExpression() instanceof MethodInvocationTree mapped)||
                    !member(u,mapped,"java.util.Optional","map",1)||
                    !(mapped.getArguments().get(0) instanceof MemberReferenceTree ref)||
                    !(binding(u,ref) instanceof ExecutableElement location)||!owner(u,location,KEY)||
                    !location.getSimpleName().contentEquals("location")||location.getParameters().size()!=0||
                    !(mapped.getMethodSelect() instanceof MemberSelectTree next)||
                    !(next.getExpression() instanceof MethodInvocationTree lookup)||
                    !member(u,lookup,REGISTRY,"getResourceKey",1)||
                    !exact(u,type(u,lookup.getArguments().get(0)),BLOCK)||
                    !(lookup.getMethodSelect() instanceof MemberSelectTree q)||!nativeRegistry(u,q.getExpression())||
                    !exact(u,type(u,call),LOCATION))return super.visitMethodInvocation(call,ignored);
                result.merge(u.relativePath(),1,Integer::sum);
                return super.visitMethodInvocation(call,ignored);
            }
        }.scan(u.tree(),null);
        return java.util.Map.copyOf(result);
    }

    private static String authorize(HistoricJavaAttribution.Unit u,TreePath path,ExpressionTree raw){
        return authorize(u,path,raw,false);
    }

    static String holderReason(HistoricJavaAttribution.Unit u,TreePath path,ExpressionTree raw) {
        return authorize(u,path,raw,true);
    }

    private static boolean checked(HistoricJavaAttribution.Unit u,ExpressionTree expr) {
        return bare(expr) instanceof MethodInvocationTree call &&
            member(u,call,NULL_CHECK,"requireNonNull",1) && staticSelect(u,call);
    }

    private static String authorize(HistoricJavaAttribution.Unit u,TreePath path,ExpressionTree raw,boolean holder){
        var receiver=unwrapNull(u,raw);
        if (!(receiver instanceof IdentifierTree)||!(binding(u,receiver) instanceof VariableElement block)||
              block.getKind()!=ElementKind.LOCAL_VARIABLE)
            return "Not a local with an immediately preceding native block lookup";
        for(var scope=u.trees().getScope(path);scope!=null;scope=scope.getEnclosingScope())
            for(var elt:scope.getLocalElements())if(elt.getSimpleName().contentEquals("net"))
                return "Qualified native output is shadowed";
        var cls=u.trees().getScope(path).getEnclosingClass();
        if(cls!=null)for(var elt:u.elements().getAllMembers(cls))if(elt.getSimpleName().contentEquals("net"))
            return "Qualified native output is shadowed";
        // Restrict to one expression/initializer statement in a block. Java expressions
        // can have intervening effects; that must not be inferred from line adjacency.
        var at=path;
        while(at.getParentPath()!=null&&!(at.getParentPath().getLeaf() instanceof BlockTree)){
            var parent=at.getParentPath().getLeaf();
            if(parent instanceof LambdaExpressionTree||parent instanceof ClassTree||parent instanceof MethodTree)
                return "Block lookup crosses a deferred execution boundary";
            at=at.getParentPath();
        }
        if(at.getParentPath()==null||!(at.getLeaf() instanceof StatementTree statement)||
            !(at.getParentPath().getLeaf() instanceof BlockTree surrounding))
            return "Block lookup has no common straight-line statement list";
        var statements=surrounding.getStatements();
        int slot=positionOf(statements,statement);
        if(holder && slot<1) return "No preceding registry lookup";
        if(!holder && (slot<2 || !exactStockBlockGuard(u,statements.get(slot-1),block)))
            return "Registered Block subclasses may observe reverse lookup through hashCode; existing exact Block.class guard required";
        var prior=statements.get(slot-(holder?1:2));
        ExpressionTree init=null;
        if(prior instanceof VariableTree d&&block.equals(binding(u,d))) init=d.getInitializer();
        if(prior instanceof ExpressionStatementTree st&&st.getExpression() instanceof AssignmentTree assignment&&
            assignment.getVariable() instanceof IdentifierTree&&block.equals(binding(u,assignment.getVariable())))
            init=assignment.getExpression();
        if(init==null||!(unwrapNull(u,init) instanceof MethodInvocationTree from)||!nativeLookup(u,from))
            return "Preceding value is not the exact native Forge block forward lookup";
        // Parentheses alone do not prove a non-null boundary in the holder profile.
        if(holder ? !checked(u,raw) && !checked(u,init) : unwrapNull(u,raw)==raw&&unwrapNull(u,init)==init)
            return "The original non-null block boundary is not explicit";
        if(!sameStatementSafeBefore(u,path,at,holder)) return "Unproved expression evaluation before registry read";
        return null;
    }

    private static boolean exactStockBlockGuard(HistoricJavaAttribution.Unit u,StatementTree statement,VariableElement block){
        if(!(statement instanceof IfTree guard)||guard.getElseStatement()!=null||
           !(bare(guard.getCondition()) instanceof BinaryTree comparison)||comparison.getKind()!=Tree.Kind.NOT_EQUAL_TO)
            return false;
        StatementTree miss=guard.getThenStatement();
        if(miss instanceof BlockTree group && group.getStatements().size()==1) miss=group.getStatements().get(0);
        if(!(miss instanceof ReturnTree)&&!(miss instanceof ThrowTree))return false;
        var receiver=bare(comparison.getLeftOperand());
        var token=bare(comparison.getRightOperand());
        return receiver instanceof MethodInvocationTree inv && member(u,inv,"java.lang.Object","getClass",0) &&
            inv.getTypeArguments().isEmpty() && inv.getMethodSelect() instanceof MemberSelectTree getter &&
            getter.getExpression() instanceof IdentifierTree id && block.equals(binding(u,id)) &&
            token instanceof MemberSelectTree cls && cls.getIdentifier().contentEquals("class") &&
            binding(u,cls.getExpression()) instanceof TypeElement owner && exact(u,owner.asType(),BLOCK);
    }

    private static ExpressionTree bare(ExpressionTree e) {
        while(e instanceof ParenthesizedTree wrapped) e=wrapped.getExpression();
        return e;
    }

    private static boolean sameStatementSafeBefore(HistoricJavaAttribution.Unit u,TreePath read,TreePath statement,boolean holder){
        for(var p=read;p!=statement;p=p.getParentPath()){
            var actual=p.getLeaf();
            var parent=p.getParentPath().getLeaf();
            if(parent instanceof ParenthesizedTree||parent instanceof ExpressionStatementTree)continue;
            if(holder && parent instanceof ReturnTree ret && ret.getExpression()==actual) continue;
            if(parent instanceof VariableTree variable&&variable.getInitializer()==actual)continue;
            if(parent instanceof AssignmentTree assign&&assign.getExpression()==actual&&assign.getVariable() instanceof IdentifierTree)continue;
            if(parent instanceof MethodInvocationTree call&&
                (call.getArguments().size()==1&&call.getArguments().get(0)==actual&&member(u,call,NULL_CHECK,"requireNonNull",1)&&staticSelect(u,call)||
                 call.getArguments().size()==1&&call.getArguments().get(0)==actual&&
                    call.getMethodSelect() instanceof MemberSelectTree meth&&meth.getExpression() instanceof IdentifierTree&&
                    binding(u,meth.getExpression()) instanceof TypeElement)) continue;
            if(parent instanceof MemberSelectTree select&&select.getExpression()==actual)continue;
            if(parent instanceof MethodInvocationTree call&&call.getMethodSelect()==actual&&call.getArguments().isEmpty())continue;
            if(parent instanceof BinaryTree bin&&bin.getKind()==Tree.Kind.PLUS&&
                 (bin.getLeftOperand()==actual||bin.getRightOperand()==actual&&inertPrefix(bin.getLeftOperand())))continue;
            // e.g. a prior getter, array read, custom dispatch or second call may mutate
            // the registry before the recorded read; do not accept those forms.
            return false;
        }
        return true;
    }

    private static boolean inertPrefix(ExpressionTree t){
        if(t instanceof LiteralTree)return true;
        return t instanceof BinaryTree b&&b.getKind()==Tree.Kind.PLUS&&inertPrefix(b.getLeftOperand())&&inertPrefix(b.getRightOperand());
    }

    private static boolean nativeLookup(HistoricJavaAttribution.Unit u,MethodInvocationTree from){
        if(!member(u,from,REGISTRY,"getValue",1)||!exact(u,type(u,from),BLOCK)||
           !exact(u,type(u,from.getArguments().get(0)),LOCATION)||
           !(from.getMethodSelect() instanceof MemberSelectTree select))return false;
        return nativeRegistry(u,select.getExpression());
    }
    static boolean nativeRegistry(HistoricJavaAttribution.Unit u,ExpressionTree receiver){
        return binding(u,receiver) instanceof VariableElement field&&
            field.getSimpleName().contentEquals("BLOCKS")&&field.getModifiers().contains(Modifier.STATIC)&&
            field.getModifiers().contains(Modifier.FINAL)&&owner(u,field,REGISTRIES)&&
            (receiver instanceof IdentifierTree||receiver instanceof MemberSelectTree named&&binding(u,named.getExpression()) instanceof TypeElement);
    }

    private static ExpressionTree unwrapNull(HistoricJavaAttribution.Unit u,ExpressionTree expr){
        while(expr instanceof ParenthesizedTree paren) expr=paren.getExpression();
        while(expr instanceof MethodInvocationTree within&&member(u,within,NULL_CHECK,"requireNonNull",1)&&staticSelect(u,within))
            expr=within.getArguments().get(0);
        return expr;
    }
    private static boolean staticSelect(HistoricJavaAttribution.Unit u,MethodInvocationTree call){
        return call.getMethodSelect() instanceof IdentifierTree||
            call.getMethodSelect() instanceof MemberSelectTree select&&binding(u,select.getExpression()) instanceof TypeElement;
    }
    private static int positionOf(List<? extends StatementTree> nodes,Tree node){
        for(int i=0;i<nodes.size();i++)if(nodes.get(i)==node)return i;
        return -1;
    }
    static Element binding(HistoricJavaAttribution.Unit u,Tree tree){
        var p=TreePath.getPath(u.tree(),tree);
        return p==null?null:u.trees().getElement(p);
    }
    static TypeMirror type(HistoricJavaAttribution.Unit u,Tree tree){
        var p=TreePath.getPath(u.tree(),tree);
        return p==null?null:u.trees().getTypeMirror(p);
    }
    static boolean exact(HistoricJavaAttribution.Unit u,TypeMirror mirror,String fqn){
        return mirror instanceof DeclaredType d&&d.asElement() instanceof TypeElement e&&e.getQualifiedName().contentEquals(fqn)&&u.trees().getPath(e)==null;
    }
    static boolean owner(HistoricJavaAttribution.Unit u,Element which,String expected){
        return which.getEnclosingElement() instanceof TypeElement t&&exact(u,t.asType(),expected);
    }
    static boolean member(HistoricJavaAttribution.Unit u,MethodInvocationTree c,String expected,String name,int arity){
        return c.getArguments().size()==arity&&binding(u,c.getMethodSelect()) instanceof ExecutableElement member&&
            owner(u,member,expected)&&member.getSimpleName().contentEquals(name)&&member.getParameters().size()==arity;
    }
    static int position(HistoricJavaAttribution.Unit u,Tree t,boolean end){
        var source=u.trees().getSourcePositions();
        return (int)(end?source.getEndPosition(u.tree(),t):source.getStartPosition(u.tree(),t));
    }
}

