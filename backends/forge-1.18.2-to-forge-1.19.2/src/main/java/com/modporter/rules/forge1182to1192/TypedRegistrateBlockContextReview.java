package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Source classifier only: proving a stock builder does not prove a native datagen run. */
final class TypedRegistrateBlockContextReview {
    private static final String BUILDER="com.tterrag.registrate.builders.BlockBuilder";
    private static final String ABSTRACT_BUILDER="com.tterrag.registrate.builders.AbstractBuilder";
    private static final String FACTORY="com.tterrag.registrate.Registrate";
    private static final String ABSTRACT_FACTORY="com.tterrag.registrate.AbstractRegistrate";
    private static final String CTX="com.tterrag.registrate.providers.DataGenContext";
    private static final String BLOCK="net.minecraft.world.level.block.Block";
    private static final String RL="net.minecraft.resources.ResourceLocation";
    private static final Set<String> LEGACY_ENTRY=Set.of("net.minecraftforge.registries.IForgeRegistryEntry",
         "net.minecraftforge.registries.ForgeRegistryEntry");

    record Span(int start,int end,String before,String after) {}
    record Finding(String file,String fileSha,int line,boolean stockBuilder,String reason,Span edit) {}

    static List<Finding> inspect(List<HistoricJavaAttribution.Unit> units){ return inspect(units,false); }
    static List<Finding> inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        var out=new ArrayList<Finding>();
        for(var u:units)new TreePathScanner<Void,Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree invoked,Void unused){
                var where=getCurrentPath();
                var call=method(u,where,invoked);
                if(call!=null&&nativeType(u,call.getReturnType(),RL)&&invoked.getMethodSelect() instanceof MemberSelectTree select){
                    var selectPath=new TreePath(where,select);
                    TreePath rp=null;
                    if(!target && call.getSimpleName().contentEquals("getRegistryName")&&call.getParameters().isEmpty()&&
                        LEGACY_ENTRY.stream().anyMatch(name->owns(u,call,name))&&select.getExpression() instanceof MethodInvocationTree entry)
                        rp=new TreePath(selectPath,entry);
                    if(target&&call.getSimpleName().contentEquals("getKey")&&call.getParameters().size()==1&&
                       owns(u,call,"net.minecraftforge.registries.IForgeRegistry")&&invoked.getArguments().size()==1&&
                       invoked.getArguments().get(0) instanceof MethodInvocationTree entry&&
                       isNativeBlockRegistry(u,new TreePath(selectPath,select.getExpression())))
                        rp=new TreePath(where,entry);
                    if(rp==null||!(rp.getLeaf() instanceof MethodInvocationTree receiver)||
                        !(receiver.getMethodSelect() instanceof MemberSelectTree ctxAccess)||
                        !(ctxAccess.getExpression() instanceof IdentifierTree name))return super.visitMethodInvocation(invoked,unused);
                    var source=method(u,rp,receiver);
                    var context=new TreePath(new TreePath(rp,ctxAccess),name);
                    if(source!=null&&owns(u,source,CTX)&&source.getSimpleName().contentEquals("getEntry")&&source.getParameters().isEmpty()&&
                        nativeType(u,u.trees().getTypeMirror(rp),BLOCK)&&u.trees().getElement(context) instanceof VariableElement parameter){
                        var problem=hold(u,where,invoked,parameter);
                        long begin=u.trees().getSourcePositions().getStartPosition(u.tree(),invoked);
                        int line=Math.toIntExact(u.tree().getLineMap().getLineNumber(begin));
                        Span edit=null;
                        if(!target&&problem==null){
                            int end=Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),invoked));
                            int receiverEnd=Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),receiver));
                            if(begin<0||end>u.source().length()||receiverEnd<=begin||end<=receiverEnd||
                               !u.source().substring(receiverEnd,end).equals(".getRegistryName()"))
                                problem="registry name source token range is not a checked direct offset";
                            else edit=new Span((int)begin,end,u.source().substring((int)begin,end),
                               "net.minecraftforge.registries.ForgeRegistries.BLOCKS.getKey("+u.source().substring((int)begin,receiverEnd)+")");
                        }
                        out.add(new Finding(u.relativePath(),u.sourceSha(),line,problem==null,
                           problem==null?"exact stock direct builder and registry path scalar":problem,edit));
                    }
                }
                return super.visitMethodInvocation(invoked,unused);
            }
        }.scan(u.tree(),null);
        return List.copyOf(out);
    }

    private static boolean isNativeBlockRegistry(HistoricJavaAttribution.Unit u,TreePath expression){
        return u.trees().getElement(expression) instanceof VariableElement field&&field.getKind()==ElementKind.FIELD&&
            field.getSimpleName().contentEquals("BLOCKS")&&field.getModifiers().containsAll(Set.of(Modifier.FINAL,Modifier.STATIC))&&
            field.getEnclosingElement() instanceof TypeElement e&&e.getQualifiedName().contentEquals("net.minecraftforge.registries.ForgeRegistries")&&
            u.trees().getPath(e)==null&&field.asType() instanceof DeclaredType d&&d.getTypeArguments().size()==1&&
            nativeType(u,d.getTypeArguments().get(0),BLOCK);
    }

    private static String hold(HistoricJavaAttribution.Unit u,TreePath call,MethodInvocationTree syntax,VariableElement param){
        var next=call.getParentPath();
        if(!(next.getLeaf() instanceof MemberSelectTree path)||path.getExpression()!=syntax||
            !(next.getParentPath().getLeaf() instanceof MethodInvocationTree f)||f.getMethodSelect()!=path||
            !(u.trees().getElement(next) instanceof ExecutableElement getter)||!owns(u,getter,RL)||
            !getter.getSimpleName().contentEquals("getPath")||!getter.getParameters().isEmpty())
            return "registry identifier is not immediately consumed as the native path scalar";
        TreePath lambda=call.getParentPath();
        for(;lambda!=null&&!(lambda.getLeaf() instanceof LambdaExpressionTree);lambda=lambda.getParentPath())
            if(lambda.getLeaf() instanceof ClassTree)return "registry context may escape to another class";
        if(lambda==null)return "registry context not from an immediate blockstate lambda";
        var closure=(LambdaExpressionTree)lambda.getLeaf();
        if(closure.getParameters().size()!=2 || !param.equals(u.trees().getElement(new TreePath(lambda,closure.getParameters().get(0)))))
            return "context receiver not the exact provider parameter";
        var parent=lambda.getParentPath();
        if(!(parent.getLeaf() instanceof MethodInvocationTree state)||state.getArguments().size()!=1||
            state.getArguments().get(0)!=closure||!(state.getMethodSelect() instanceof MemberSelectTree method)||
            !(method.getExpression() instanceof MethodInvocationTree block))
            return "not an immediate native blockstate builder callback";
        var stock=method(u,parent,state);
        if(stock==null||!owns(u,stock,BUILDER)||!stock.getSimpleName().contentEquals("blockstate")||stock.getParameters().size()!=1)
            return "unverified blockstate publisher";
        var terminal=parent.getParentPath();
        var reg=terminal.getParentPath();
        if(!(terminal.getLeaf() instanceof MemberSelectTree name)||name.getExpression()!=state||
            !(reg.getLeaf() instanceof MethodInvocationTree commit)||commit.getMethodSelect()!=name||
            !(u.trees().getElement(terminal) instanceof ExecutableElement enrollment)||
            !(owns(u,enrollment,BUILDER)||owns(u,enrollment,ABSTRACT_BUILDER))||
            !enrollment.getSimpleName().contentEquals("register")||!enrollment.getParameters().isEmpty())
            return "builder registration is not the exact stock terminal call";
        var b=new TreePath(new TreePath(parent,method),block);
        var build=method(u,b,block);
        if(build==null||!owns(u,build,ABSTRACT_FACTORY)||!build.getSimpleName().contentEquals("block")||
            build.getParameters().size()!=2||!(block.getMethodSelect() instanceof MemberSelectTree bc))
            return "builder is not from the direct stock factory";
        var maker=new TreePath(new TreePath(b,bc),bc.getExpression());
        if(!(u.trees().getElement(maker) instanceof VariableElement field)||field.getKind()!=ElementKind.FIELD||
            !field.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))||
            !nativeType(u,field.asType(),FACTORY))
            return "stock factory field is not private static final with the exact native type";
        var fld=u.trees().getPath(field);
        if(fld==null||!(fld.getLeaf() instanceof VariableTree variable)||!(variable.getInitializer() instanceof MethodInvocationTree create))
            return "no attributed stock factory initializer";
        var made=method(u,new TreePath(fld,create),create);
        if(made==null||!owns(u,made,FACTORY)||!made.getSimpleName().contentEquals("create")||
            !made.getModifiers().contains(Modifier.STATIC)||made.getParameters().size()!=1||
            !nativeType(u,made.getReturnType(),FACTORY))
            return "factory may produce a customized Registrate builder";
        return null;
    }

    private static ExecutableElement method(HistoricJavaAttribution.Unit u,TreePath path,MethodInvocationTree call){
        var m=u.trees().getElement(new TreePath(path,call.getMethodSelect()));
        return m instanceof ExecutableElement exec?exec:null;
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,ExecutableElement e,String q){
        return e.getEnclosingElement() instanceof TypeElement te&&te.getQualifiedName().contentEquals(q)&&u.trees().getPath(te)==null;
    }
    private static boolean nativeType(HistoricJavaAttribution.Unit u,TypeMirror type,String q){
        return type instanceof DeclaredType d&&d.asElement() instanceof TypeElement te&&te.getQualifiedName().contentEquals(q)&&u.trees().getPath(te)==null;
    }
}
