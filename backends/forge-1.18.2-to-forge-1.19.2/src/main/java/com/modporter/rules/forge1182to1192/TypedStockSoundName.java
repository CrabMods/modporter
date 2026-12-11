package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import java.util.*;

/** Plans only a stock static SoundEvents field called through the historic getter and immediately converted to a native string.
 * The caller supplies a verified common stock-key map. The caller owns reviewed stock runtime pins, verifies binary roles, and must apply only through the atomic original-source transaction. */
final class TypedStockSoundName {
    private static final String EVENTS="net.minecraft.sounds.SoundEvents";
    private static final String SOUND="net.minecraft.sounds.SoundEvent";
    private static final String NAME_OLD="net.minecraftforge.registries.ForgeRegistryEntry";
    private static final String RESOURCE="net.minecraft.resources.ResourceLocation";
    record Edit(String relativePath,String sourceSha,int start,int end,String oldText,String projectedName,String provedStockKey) {}
    record Hold(String path,int line,String reason) {}
    record Plan(List<Edit> candidates,List<Hold> holds){Plan{candidates=List.copyOf(candidates);holds=List.copyOf(holds);}}
    private TypedStockSoundName() {}

    static Plan inspect(HistoricJavaAttribution.Unit u,Map<String,String> sameStockKeys) {
        var edits=new ArrayList<Edit>(); var holds=new ArrayList<Hold>();
        new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree out,Void unused) {
                var p=getCurrentPath();
                if(!member(u,p,RESOURCE,"toString","java.lang.String",false)||!out.getArguments().isEmpty()||
                    !(out.getMethodSelect() instanceof MemberSelectTree stringify)||
                    !(stringify.getExpression() instanceof MethodInvocationTree read)||
                    !(read.getMethodSelect() instanceof MemberSelectTree getName)||
                    !read.getArguments().isEmpty())return super.visitMethodInvocation(out,unused);
                var rp=new TreePath(new TreePath(p,stringify),read);
                if(!member(u,rp,NAME_OLD,"getRegistryName",RESOURCE,true))return super.visitMethodInvocation(out,unused);
                if(!(getName.getExpression() instanceof MemberSelectTree ref))return super.visitMethodInvocation(out,unused);
                var refPath=new TreePath(new TreePath(rp,getName),ref);
                var field=u.trees().getElement(refPath);
                var qualifier=u.trees().getElement(new TreePath(refPath,ref.getExpression()));
                if(!(field instanceof VariableElement member)||member.getKind()!=ElementKind.FIELD||
                    !(member.getEnclosingElement() instanceof TypeElement declaring)||!declaring.getQualifiedName().contentEquals(EVENTS)||
                    !declaring.equals(qualifier)||u.trees().getPath(declaring)!=null||u.trees().getPath(member)!=null||
                    !member.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))||
                    !(member.asType() instanceof DeclaredType nativeSound)||!(nativeSound.asElement() instanceof TypeElement type)||
                    !type.getQualifiedName().contentEquals(SOUND)||u.trees().getPath(type)!=null)
                    return super.visitMethodInvocation(out,unused);
                String fieldName=member.getSimpleName().toString();
                var known=sameStockKeys.get(fieldName);
                if(known==null){
                    holds.add(new Hold(u.relativePath(),line(u,getName),"Native old and target catalog cannot prove the same stock sound key"));
                    return super.visitMethodInvocation(out,unused);
                }
                long end=u.trees().getSourcePositions().getEndPosition(u.tree(),getName);
                String token="getRegistryName";
                if(end<token.length()||end>u.source().length()||!u.source().substring((int)end-token.length(),(int)end).equals(token)){
                    holds.add(new Hold(u.relativePath(),line(u,getName),"Cannot bind exact original stock sound identifier span"));
                    return super.visitMethodInvocation(out,unused);
                }
                edits.add(new Edit(u.relativePath(),u.sourceSha(),(int)end-token.length(),(int)end,token,"getLocation",known));
                return super.visitMethodInvocation(out,unused);
            }
        }.scan(u.tree(),null);
        return new Plan(edits,holds);
    }
    private static int line(HistoricJavaAttribution.Unit u,Tree t) {
        return (int)u.tree().getLineMap().getLineNumber(u.trees().getSourcePositions().getStartPosition(u.tree(),t));
    }
    private static boolean member(HistoricJavaAttribution.Unit u,TreePath p,String owner,String name,String returns,boolean requireFinal) {
        var x=u.trees().getElement(p);
        return x instanceof ExecutableElement e&&e.getEnclosingElement() instanceof TypeElement t&&
            t.getQualifiedName().contentEquals(owner)&&u.trees().getPath(t)==null&&u.trees().getPath(e)==null&&
            e.getKind()==ElementKind.METHOD&&e.getSimpleName().contentEquals(name)&&e.getParameters().isEmpty()&&
            !e.getModifiers().contains(Modifier.STATIC)&&(!requireFinal||e.getModifiers().contains(Modifier.FINAL))&&
            u.types().erasure(e.getReturnType()).toString().equals(returns);
    }
}
