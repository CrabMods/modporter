package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Verifies the emitted stock event guard and each registration against the real target SDK. */
final class TypedPreparedSoundTargetBinding {
    private static final String EVENT="net.minecraftforge.registries.RegisterEvent";
    private static final String KEYS="net.minecraftforge.registries.ForgeRegistries.Keys";
    private static final String REGISTRY="net.minecraftforge.registries.IForgeRegistry";
    private static final String SOUND="net.minecraft.sounds.SoundEvent";

    static void verify(List<HistoricJavaAttribution.Unit> units,Collection<TypedPreparedSoundRegistration.Plan> plans){
        var pending=new HashMap<String,TypedPreparedSoundRegistration.Plan>();
        for(var p:plans) require(pending.put(p.file()+"\n"+p.owner()+"\n"+p.callback(),p)==null);
        for(var unit:units) for(var type:unit.tree().getTypeDecls()){
            if(!(type instanceof ClassTree container))continue;
            var tp=TreePath.getPath(unit.tree(),container);
            if(!(unit.trees().getElement(tp) instanceof TypeElement owner))continue;
            for(var node:container.getMembers()){
                if(!(node instanceof MethodTree method))continue;
                var path=new TreePath(tp,method);
                if(!(unit.trees().getElement(path) instanceof ExecutableElement exe) || exe.getParameters().size()!=1 ||
                    !named(unit,exe.getParameters().get(0).asType(),EVENT))continue;
                var p=pending.remove(unit.relativePath()+"\n"+owner.getQualifiedName()+"\n"+method.getName());
                if(p==null)continue;
                var event=exe.getParameters().get(0);
                var body=method.getBody();
                require(body!=null && body.getStatements().size()==1+p.registrationOrder().size());
                var bp=new TreePath(path,body);
                var first=body.getStatements().get(0);
                require(first instanceof IfTree);
                var guard=(IfTree)first;
                require(guard.getElseStatement()==null && guard.getThenStatement() instanceof ReturnTree ret &&
                    ret.getExpression()==null && guard.getCondition() instanceof ParenthesizedTree);
                var gp=new TreePath(bp,guard);
                var paren=(ParenthesizedTree)guard.getCondition();
                require(paren.getExpression() instanceof BinaryTree check && check.getKind()==Tree.Kind.NOT_EQUAL_TO);
                var check=(BinaryTree)paren.getExpression();
                var cp=new TreePath(new TreePath(gp,paren),check);
                var key=unit.trees().getElement(new TreePath(cp,check.getRightOperand()));
                require(key instanceof VariableElement f && key.getKind()==ElementKind.FIELD &&
                    f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL,Modifier.STATIC))
                    && f.getSimpleName().contentEquals("SOUND_EVENTS") && owns(unit,f,KEYS));
                require(key.asType() instanceof DeclaredType kd && named(unit,kd,"net.minecraft.resources.ResourceKey")
                    && kd.getTypeArguments().size()==1 && kd.getTypeArguments().get(0) instanceof DeclaredType r
                    && named(unit,r,"net.minecraft.core.Registry") && r.getTypeArguments().size()==1
                    && named(unit,r.getTypeArguments().get(0),SOUND));
                receiverCall(unit,cp,check.getLeftOperand(),event,EVENT,"getRegistryKey");
                for(int i=0;i<p.registrationOrder().size();i++){
                    var expression=body.getStatements().get(i+1);
                    require(expression instanceof ExpressionStatementTree && ((ExpressionStatementTree)expression).getExpression() instanceof MethodInvocationTree);
                    var call=(MethodInvocationTree)((ExpressionStatementTree)expression).getExpression();
                    var ap=new TreePath(new TreePath(bp,expression),call);
                    require(call.getMethodSelect() instanceof MemberSelectTree && call.getArguments().size()==2);
                    var methodSelect=(MemberSelectTree)call.getMethodSelect();
                    var sp=new TreePath(ap,methodSelect);
                    require(methodSelect.getIdentifier().contentEquals("register") &&
                        unit.trees().getElement(sp) instanceof ExecutableElement register && owns(unit,register,REGISTRY)
                        && register.getParameters().size()==2
                        && named(unit,register.getParameters().get(0).asType(),"net.minecraft.resources.ResourceLocation"));
                    receiverCall(unit,sp,methodSelect.getExpression(),event,EVENT,"getForgeRegistry");
                    var field=unit.trees().getElement(new TreePath(ap,call.getArguments().get(1)));
                    require(field instanceof VariableElement regField && regField.getKind()==ElementKind.FIELD
                        && regField.getEnclosingElement().equals(owner)
                        && regField.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))
                        && regField.getSimpleName().contentEquals(p.registrationOrder().get(i))
                        && named(unit,regField.asType(),SOUND));
                    verifyDetachedKey(unit,ap,call.getArguments().get(0),field);
                }
            }
        }
        require(pending.isEmpty());
    }

    private static void verifyDetachedKey(HistoricJavaAttribution.Unit u,TreePath parent,ExpressionTree key,Element field) {
        require(key instanceof NewClassTree);
        var fresh=(NewClassTree)key;
        var kp=new TreePath(parent,key);
        var ctor=u.trees().getElement(kp);
        require(ctor instanceof ExecutableElement m && owns(u,m,"net.minecraft.resources.ResourceLocation")
            && m.getKind()==ElementKind.CONSTRUCTOR && m.getParameters().size()==1
            && named(u,m.getParameters().get(0).asType(),"java.lang.String")
            && fresh.getArguments().size()==1 && fresh.getClassBody()==null && fresh.getEnclosingExpression()==null);
        var format=fresh.getArguments().get(0);
        require(format instanceof MethodInvocationTree);
        var stringify=(MethodInvocationTree)format;
        require(stringify.getArguments().isEmpty() && stringify.getMethodSelect() instanceof MemberSelectTree);
        var select=(MemberSelectTree)stringify.getMethodSelect();
        var sp=new TreePath(new TreePath(kp,format),select);
        require(select.getIdentifier().contentEquals("toString")
            && owns(u,u.trees().getElement(sp),"net.minecraft.resources.ResourceLocation"));
        receiverCall(u,sp,select.getExpression(),field,SOUND,"getLocation");
    }

    private static void receiverCall(HistoricJavaAttribution.Unit u,TreePath parent,ExpressionTree node,
                                     Element receiver,String owner,String method) {
        require(node instanceof MethodInvocationTree x && x.getArguments().isEmpty() && x.getMethodSelect() instanceof MemberSelectTree);
        var call=(MethodInvocationTree)node;
        var select=(MemberSelectTree)call.getMethodSelect();
        var s=new TreePath(new TreePath(parent,call),select);
        require(select.getIdentifier().contentEquals(method) && owns(u,u.trees().getElement(s),owner)
            && receiver.equals(u.trees().getElement(new TreePath(s,select.getExpression()))));
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element m,String kind){
        return m!=null && m.getEnclosingElement() instanceof TypeElement t &&
            t.getQualifiedName().contentEquals(kind) && u.trees().getPath(t)==null;
    }
    private static boolean named(HistoricJavaAttribution.Unit u,TypeMirror m,String kind){
        return m instanceof DeclaredType d && d.asElement() instanceof TypeElement t &&
            t.getQualifiedName().contentEquals(kind) && u.trees().getPath(t)==null;
    }
    private static void require(boolean b){if(!b)throw new IllegalArgumentException("target prepared sound callback, key, or ordered value identity unproved");}
}
