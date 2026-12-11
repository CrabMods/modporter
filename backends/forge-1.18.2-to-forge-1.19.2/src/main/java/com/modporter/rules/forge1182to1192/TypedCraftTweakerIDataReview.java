package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Reports the exact historical script-facing IData value boundary; never authorizes a Java ABI rewrite. */
final class TypedCraftTweakerIDataReview {
    static final String OLD="com.blamejared.crafttweaker.api.data.base.IData";
    static final String TARGET="com.blamejared.crafttweaker.api.data.IData";
    private static final String CT="com.blamejared.crafttweaker.api.annotation.ZenRegister";
    private static final String NAME="org.openzen.zencode.java.ZenCodeType.Name";
    private static final String METHOD="org.openzen.zencode.java.ZenCodeType.Method";
    private static final String TAG="net.minecraft.nbt.Tag";
    private static final String COMPOUND="net.minecraft.nbt.CompoundTag";
    record Finding(String file,int line,boolean exactCompoundConsumer,String reason) {}

    static List<Finding> inspect(List<HistoricJavaAttribution.Unit> units){
        var findings=new ArrayList<Finding>();
        for(var u:units){
            new TreePathScanner<Void,Void>(){
                @Override public Void visitMethod(MethodTree declaration,Void unused){
                    var path=getCurrentPath();
                    if(!(u.trees().getElement(path) instanceof ExecutableElement method))
                        return super.visitMethod(declaration,unused);
                    for(var parameter:method.getParameters()){
                        if(!nativeType(u,parameter.asType(),OLD))continue;
                        boolean script=annotated(u,method,METHOD)&&annotated(u,method.getEnclosingElement(),CT)&&
                                       annotated(u,method.getEnclosingElement(),NAME);
                        boolean closed=script && compound(u,path,declaration,parameter);
                        String reason;
                        if(!script)reason="The exact historical IData owner is present, but native ZenScript registration was not proved";
                        else if(!closed)reason="IData flows beyond one exact native CompoundTag cast or into another lexical scope";
                        else if(!method.getModifiers().contains(Modifier.PRIVATE))
                            reason="Exact ZenScript CompoundTag value shape, but the Java method signature remains externally callable";
                        else reason="Exact native CompoundTag value shape found; no automatic Java ABI adaptation is enabled";
                        long start=u.trees().getSourcePositions().getStartPosition(u.tree(),declaration);
                        int line=Math.toIntExact(u.tree().getLineMap().getLineNumber(start));
                        findings.add(new Finding(u.relativePath(),line,closed,reason));
                    }
                    return super.visitMethod(declaration,unused);
                }
            }.scan(u.tree(),null);
        }
        return List.copyOf(findings);
    }

    private static boolean compound(HistoricJavaAttribution.Unit u,TreePath declaration,MethodTree m,VariableElement var){
        if(m.getBody()==null)return false;
        var scanner=new TreePathScanner<Void,Void>(){
            int exact=0;
            boolean bad=false;
            @Override public Void visitIdentifier(IdentifierTree ref,Void unused){
                var path=getCurrentPath();
                if(!var.equals(u.trees().getElement(path)))return super.visitIdentifier(ref,unused);
                var p=path.getParentPath();
                var call=p.getParentPath();
                var cast=call.getParentPath();
                for(var up=cast;up!=null&&up!=declaration;up=up.getParentPath())
                    if(up.getLeaf() instanceof ClassTree||up.getLeaf() instanceof LambdaExpressionTree||
                       up.getLeaf() instanceof MemberReferenceTree)bad=true;
                if(!(p.getLeaf() instanceof MemberSelectTree member)||member.getExpression()!=ref||
                   !(call.getLeaf() instanceof MethodInvocationTree invocation)||invocation.getMethodSelect()!=member||
                   !invocation.getArguments().isEmpty()||!invocation.getTypeArguments().isEmpty()||
                   !(u.trees().getElement(p) instanceof ExecutableElement method)||
                   !method.getSimpleName().contentEquals("getInternal")||!method.getParameters().isEmpty()||
                   !binaryType(u,method.getEnclosingElement(),OLD)||!nativeType(u,method.getReturnType(),TAG)||
                   !(cast.getLeaf() instanceof TypeCastTree as)||as.getExpression()!=invocation||
                   !nativeType(u,u.trees().getTypeMirror(new TreePath(cast,as.getType())),COMPOUND))bad=true;
                else exact++;
                return super.visitIdentifier(ref,unused);
            }
        };
        scanner.scan(new TreePath(declaration,m.getBody()),null);
        return !scanner.bad && scanner.exact==1;
    }
    private static boolean annotated(HistoricJavaAttribution.Unit u,Element e,String name){
        return e.getAnnotationMirrors().stream().anyMatch(a->nativeType(u,a.getAnnotationType(),name));
    }
    private static boolean nativeType(HistoricJavaAttribution.Unit u,TypeMirror t,String name){
        return t instanceof DeclaredType type && binaryType(u,type.asElement(),name);
    }
    private static boolean binaryType(HistoricJavaAttribution.Unit u,Element element,String name){
        return element instanceof TypeElement t && t.getQualifiedName().contentEquals(name) && u.trees().getPath(t)==null;
    }
}
