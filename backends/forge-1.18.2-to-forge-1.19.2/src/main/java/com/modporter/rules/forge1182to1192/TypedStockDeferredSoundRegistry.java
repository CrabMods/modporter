package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

final class TypedStockDeferredSoundRegistry {
    private static final String DEFERRED="net.minecraftforge.registries.DeferredRegister";
    private static final String SOUND="net.minecraft.sounds.SoundEvent";
    private static final String KEYS="net.minecraftforge.registries.ForgeRegistries.Keys";
    private static final String RESOURCE_KEY="net.minecraft.resources.ResourceKey";
    private static final String REGISTRY="net.minecraft.core.Registry";
    record Edit(int start,int end,String before,String replacement){}
    record Site(String file,String sha,int line,String refusal,Edit edit){}

    static List<Site> inspect(List<HistoricJavaAttribution.Unit> units,boolean target){
        var out=new ArrayList<Site>();
        for(var u:units)new TreePathScanner<Void,Void>(){
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored){
                if(!(binding(u,call.getMethodSelect()) instanceof ExecutableElement m)||!owner(u,m,DEFERRED)||
                    !m.getSimpleName().contentEquals("create")||!m.getModifiers().contains(Modifier.STATIC)||
                    m.getParameters().size()!=2||call.getArguments().size()!=2||
                    !nativeType(u,m.getParameters().get(0).asType(),target?RESOURCE_KEY:"java.lang.Class")||
                    !nativeType(u,m.getParameters().get(1).asType(),"java.lang.String"))
                    return super.visitMethodInvocation(call,ignored);
                var key=call.getArguments().get(0);
                if(target){
                    if(isSoundKey(u,key)&&!valueQualified(u,call.getMethodSelect())&&
                        parameter(u,type(u,call),DEFERRED,SOUND))
                        add(key,null,null);
                    return super.visitMethodInvocation(call,ignored);
                }
                if(valueQualified(u,call.getMethodSelect())) {
                    add(key,"The original static DeferredRegister call evaluates a value qualifier",null);
                    return super.visitMethodInvocation(call,ignored);
                }
                if(!(key instanceof MemberSelectTree selector)||!selector.getIdentifier().contentEquals("class")||
                    !(binding(u,selector.getExpression()) instanceof TypeElement c)||!nativeType(u,c.asType(),SOUND)||
                    !parameter(u,type(u,call),DEFERRED,SOUND)){
                    add(key,"Only the exact engine SoundEvent class literal has a proved stock registry key",null);
                    return super.visitMethodInvocation(call,ignored);
                }
                int start=position(u,key,false),end=position(u,key,true);
                if(shadowed(u,getCurrentPath())){
                    add(key,"Fully qualified Forge registry key is shadowed",null);
                } else if(start<0||end<=start||end>u.source().length()){
                    add(key,"Unproved source token range",null);
                } else {
                    String source=u.source().substring(start,end);
                    if(!Set.of("SoundEvent.class",SOUND+".class").contains(source)){
                        add(key,"Noncanonical class literal would discard source trivia",null);
                    } else add(key,null,new Edit(start,end,source,KEYS+".SOUND_EVENTS"));
                }
                return super.visitMethodInvocation(call,ignored);
            }
            private void add(Tree node,String refusal,Edit edit){
                int i=position(u,node,false);
                out.add(new Site(u.relativePath(),u.sourceSha(),i<0?0:(int)u.tree().getLineMap().getLineNumber(i),refusal,edit));
            }
        }.scan(u.tree(),null);
        return List.copyOf(out);
    }

    private static boolean valueQualified(HistoricJavaAttribution.Unit u,ExpressionTree selector){
        return selector instanceof MemberSelectTree staticSelection&&
            !(binding(u,staticSelection.getExpression()) instanceof TypeElement);
    }
    private static boolean isSoundKey(HistoricJavaAttribution.Unit u,ExpressionTree t){
        if(!(binding(u,t) instanceof VariableElement f)||!owner(u,f,KEYS)||
           !f.getSimpleName().contentEquals("SOUND_EVENTS")||
           !f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))||
           t instanceof MemberSelectTree select&&!(binding(u,select.getExpression()) instanceof TypeElement))
           return false;
        if(!nativeType(u,f.asType(),RESOURCE_KEY)||!(f.asType() instanceof DeclaredType key)||
            key.getTypeArguments().size()!=1)return false;
        return parameter(u,key.getTypeArguments().get(0),REGISTRY,SOUND);
    }
    private static boolean parameter(HistoricJavaAttribution.Unit u,TypeMirror t,String current,String argument){
        return nativeType(u,t,current)&&t instanceof DeclaredType d&&d.getTypeArguments().size()==1&&
            nativeType(u,d.getTypeArguments().get(0),argument);
    }
    private static boolean shadowed(HistoricJavaAttribution.Unit u,TreePath p){
        for(var scope=u.trees().getScope(p);scope!=null;scope=scope.getEnclosingScope()){
            for(var e:scope.getLocalElements())if(e.getSimpleName().contentEquals("net"))return true;
        }
        var type=u.trees().getScope(p).getEnclosingClass();
        if(type!=null)for(var e:u.elements().getAllMembers(type))if(e.getSimpleName().contentEquals("net"))return true;
        return false;
    }
    private static Element binding(HistoricJavaAttribution.Unit u,Tree t) {
        var p=TreePath.getPath(u.tree(),t);
        return p==null?null:u.trees().getElement(p);
    }
    private static TypeMirror type(HistoricJavaAttribution.Unit u,Tree t) {
        var p=TreePath.getPath(u.tree(),t);
        return p==null?null:u.trees().getTypeMirror(p);
    }
    private static boolean nativeType(HistoricJavaAttribution.Unit u,TypeMirror t,String fqn){
        return t instanceof DeclaredType d&&d.asElement() instanceof TypeElement e&&
            e.getQualifiedName().contentEquals(fqn)&&u.trees().getPath(e)==null;
    }
    private static boolean owner(HistoricJavaAttribution.Unit u,Element e,String fqn){
        return e.getEnclosingElement() instanceof TypeElement t&&nativeType(u,t.asType(),fqn);
    }
    private static int position(HistoricJavaAttribution.Unit u,Tree t,boolean end){
        var p=u.trees().getSourcePositions();
        return (int)(end?p.getEndPosition(u.tree(),t):p.getStartPosition(u.tree(),t));
    }
}

