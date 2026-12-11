package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.Types;

/** Only static stock BlockPos menu open with a freshly produced stock menu provider. */
final class TypedBlockPositionMenuOpen {
    private static final String HOOK = "net.minecraftforge.network.NetworkHooks";
    private static final String PLAYER = "net.minecraft.server.level.ServerPlayer";
    private static final String PROVIDER = "net.minecraft.world.MenuProvider";
    private static final String STOCK = "net.minecraft.world.SimpleMenuProvider";
    private static final String POSITION = "net.minecraft.core.BlockPos";
    record Site(int start,int end,String before,String after) {}

    static Optional<Site> inspect(Trees trees,Types types,TreePath invocation,String source,boolean target) {
        String old=target?"openScreen":"openGui";
        if(!(invocation.getLeaf() instanceof MethodInvocationTree call) ||
            !(call.getMethodSelect() instanceof MemberSelectTree selector)||call.getArguments().size()!=3 ||
            !call.getTypeArguments().isEmpty())return Optional.empty();
        var method=trees.getElement(invocation);
        var qualify=new TreePath(new TreePath(invocation,selector),selector.getExpression());
        var signer=trees.getElement(qualify);
        if(!(method instanceof ExecutableElement picked) || !picked.getSimpleName().contentEquals(old) ||
           !picked.getModifiers().contains(Modifier.STATIC) || picked.getReturnType().getKind()!=TypeKind.VOID ||
           !(picked.getEnclosingElement() instanceof TypeElement owner)||signer!=owner||
           !owner.getQualifiedName().contentEquals(HOOK)||trees.getPath(owner)!=null||picked.getParameters().size()!=3)
            return Optional.empty();
        String[] expected={PLAYER,PROVIDER,POSITION};
        for(int i=0;i<3;i++){
            TypeMirror t=types.erasure(picked.getParameters().get(i).asType());
            if(!named(types,t,expected[i]))return Optional.empty();
        }
        var actual=call.getArguments().get(1);
        var build=new TreePath(invocation,actual);
        while(actual instanceof ParenthesizedTree p){
            actual=p.getExpression();
            build=new TreePath(build,actual);
        }
        if(!(actual instanceof NewClassTree closed)||closed.getClassBody()!=null||closed.getEnclosingExpression()!=null||
            !(trees.getElement(build) instanceof ExecutableElement constructor) ||
            !(constructor.getEnclosingElement() instanceof TypeElement stock)||
            !stock.getQualifiedName().contentEquals(STOCK)||trees.getPath(stock)!=null||constructor.getParameters().size()!=2||
            !named(types,constructor.getParameters().get(0).asType(),"net.minecraft.world.inventory.MenuConstructor")||
            !named(types,constructor.getParameters().get(1).asType(),"net.minecraft.network.chat.Component"))
            return Optional.empty();
        // This native supplier remains lazy: no calls other than the exact vanilla factory,
        // and reads its own id/inventory parameters rather than capturing user state.
        if(!(closed.getArguments().get(0) instanceof LambdaExpressionTree lambda) ||
            lambda.getParameters().size()!=3 || !(lambda.getBody() instanceof MethodInvocationTree factory) ||
            !(factory.getMethodSelect() instanceof MemberSelectTree fsel) || factory.getArguments().size()!=2 ||
            !(closed.getArguments().get(1) instanceof IdentifierTree title) ||
            !(trees.getElement(new TreePath(build,title)) instanceof VariableElement tv) ||
            tv.getKind()!=ElementKind.PARAMETER) return Optional.empty();
        var l=new TreePath(build,lambda);
        var factoryPath=new TreePath(l,factory);
        var fownerPath=new TreePath(new TreePath(factoryPath,fsel),fsel.getExpression());
        var exactFactory=trees.getElement(factoryPath);
        if(!(exactFactory instanceof ExecutableElement chest) || !chest.getSimpleName().contentEquals("threeRows") ||
            !chest.getModifiers().contains(Modifier.STATIC) || chest.getParameters().size()!=2 ||
            !(chest.getEnclosingElement() instanceof TypeElement nativeChest) ||
            trees.getElement(fownerPath)!=nativeChest || !nativeChest.getQualifiedName().contentEquals(
                "net.minecraft.world.inventory.ChestMenu") || trees.getPath(nativeChest)!=null ||
            chest.getParameters().get(0).asType().getKind()!=TypeKind.INT ||
            !named(types,chest.getParameters().get(1).asType(),"net.minecraft.world.entity.player.Inventory"))
            return Optional.empty();
        for(int i=0;i<2;i++){
            var arg=factory.getArguments().get(i);
            if(!(arg instanceof IdentifierTree)||!Objects.equals(trees.getElement(new TreePath(l,lambda.getParameters().get(i))),
                trees.getElement(new TreePath(factoryPath,arg))))return Optional.empty();
        }
        long end=trees.getSourcePositions().getEndPosition(invocation.getCompilationUnit(),selector);
        if(end<old.length()||end>source.length())return Optional.empty();
        int from=(int)end-old.length();
        if(!source.substring(from,(int)end).equals(old))return Optional.empty();
        return Optional.of(new Site(from,(int)end,old,"openScreen"));
    }

    static boolean isNativeOld(Trees trees,TreePath use) {
        return trees.getElement(use) instanceof ExecutableElement method &&
            method.getSimpleName().contentEquals("openGui") &&
            method.getEnclosingElement() instanceof TypeElement owner &&
            owner.getQualifiedName().contentEquals(HOOK) && trees.getPath(owner)==null;
    }

    private static boolean named(Types types,TypeMirror mirror,String name){
        return mirror.getKind()==TypeKind.DECLARED&&types.asElement(mirror) instanceof TypeElement t &&
            t.getQualifiedName().contentEquals(name);
    }
}
