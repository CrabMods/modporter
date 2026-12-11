package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

/** Closed private native serializer registrations; the old registry key is not an alias. */
final class TypedEntitySerializerReview {
    private static final String LEGACY="net.minecraftforge.registries.DataSerializerEntry";
    private static final String DIRECT="net.minecraft.network.syncher.EntityDataSerializer";
    private static final String REG="net.minecraftforge.registries.DeferredRegister";
    private static final String KEYS="net.minecraftforge.registries.ForgeRegistries.Keys";
    private static final String BUS="net.minecraftforge.eventbus.api.IEventBus";
    private static final String FML="net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext";
    private static final String RESOURCE_KEY="net.minecraft.resources.ResourceKey";
    record Span(String path,String sha,int start,int end,String before,String after) {}
    record Hold(String path,long line,String reason) {}
    record Identity(String path,String field,String namespace,List<String> entries) {}
    record Plan(List<Span> edits,List<Hold> holds,List<Identity> identities) {}
    private record Found(HistoricJavaAttribution.Unit u,TreePath p,VariableElement el,VariableTree syntax) {}
    private record Use(HistoricJavaAttribution.Unit u,TreePath p) {}
    private static final class Rejection extends IllegalArgumentException {
        Rejection(String why){super(why);}
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> all,boolean target) {
        String sideField=target?"ENTITY_DATA_SERIALIZERS":"DATA_SERIALIZERS";
        String sideType=target?DIRECT:LEGACY;
        var fields=new ArrayList<Found>();
        var uses=new HashMap<Element,List<Use>>();
        var nominal=new ArrayList<Use>();
        var external=new ArrayList<Use>();
        var imports=new ArrayList<Use>();
        var touched=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
        var edits=new ArrayList<Span>();var held=new ArrayList<Hold>();var ids=new ArrayList<Identity>();
        for(var u:all)new TreePathScanner<Void,Void>(){
            @Override public Void visitImport(ImportTree t,Void unused){
                var p=new TreePath(getCurrentPath(),t.getQualifiedIdentifier());
                if(!target&&!t.isStatic()&&typeElement(u,u.trees().getElement(p),LEGACY)){
                    imports.add(new Use(u,p));return null;
                }
                return super.visitImport(t,unused);
            }
            @Override public Void visitVariable(VariableTree t,Void unused){
                var p=getCurrentPath();var el=u.trees().getElement(p);
                if(el instanceof VariableElement field&&regType(u,field.asType(),sideType,target))
                    fields.add(new Found(u,p,field,t));
                return super.visitVariable(t,unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree t,Void unused){record();return super.visitMemberSelect(t,unused);}
            @Override public Void visitIdentifier(IdentifierTree t,Void unused){record();return super.visitIdentifier(t,unused);}
            @Override public Void visitMemberReference(MemberReferenceTree t,Void unused){record();return super.visitMemberReference(t,unused);}
            @Override public Void visitLiteral(LiteralTree t,Void unused){
                if(!target && t.getValue() instanceof String v &&
                    (v.equals("data_serializers")||v.equals("minecraft:data_serializers")||v.equals(LEGACY)))
                    external.add(new Use(u,getCurrentPath()));
                return super.visitLiteral(t,unused);
            }
            private void record(){
                var p=getCurrentPath();var e=u.trees().getElement(p);
                if(e instanceof VariableElement)uses.computeIfAbsent(e,ignored->new ArrayList<>()).add(new Use(u,p));
                if(!target&&typeElement(u,e,LEGACY)||nativeKey(u,e,sideField,sideType,target))
                    nominal.add(new Use(u,p));
                if(e instanceof ExecutableElement x && (TypedEntityJoinCallbackReview.observesPrivateSignature(u,x)||
                    owns(u,x,"java.lang.Class")&&Set.of("forName","getDeclaredField","getDeclaredFields").contains(x.getSimpleName().toString())||
                    owns(u,x,"java.lang.invoke.MethodHandles.Lookup")&&Set.of("findStaticGetter","findStaticSetter","unreflectGetter","unreflectSetter")
                        .contains(x.getSimpleName().toString())))
                    external.add(new Use(u,p));
            }
        }.scan(u.tree(),null);

        if(fields.isEmpty()&&nominal.isEmpty()&&imports.isEmpty())return new Plan(List.of(),List.of(),List.of());
        for(var f:fields){
            try {
                var identity=inspectField(f,uses.getOrDefault(f.el,List.of()),sideField,sideType,target,touched,edits);
                ids.add(identity);
            } catch(Rejection reason){held.add(hold(f.u,f.syntax,reason.getMessage()));}
        }
        var registryEntries=new HashSet<String>();
        for(var id:ids)for(var name:id.entries())if(!registryEntries.add(id.namespace()+":"+name))
            held.add(new Hold(id.path(),1,"Duplicate entity data serializer key across private registrations"));
        for(var n:nominal)if(!touched.contains(n.p.getLeaf()))
            held.add(hold(n.u,n.p.getLeaf(),"Old serializer entry or registry-key use is outside the exact private cohort"));
        if(!fields.isEmpty())for(var leak:external)
            held.add(hold(leak.u,leak.p.getLeaf(),"Existing private serializer reflection or explicit legacy registry-key text is observed"));
        for(var i:imports){
            try {
                need(fields.stream().anyMatch(f->f.u.relativePath().equals(i.u.relativePath())),
                    "Unused old serializer entry import has no authorized private registration");
                var spanTree=i.p.getParentPath().getLeaf();
                edit(i.u,edits,spanTree,"import "+LEGACY+";","");
            } catch(Rejection reason){held.add(hold(i.u,i.p.getLeaf(),reason.getMessage()));}
        }
        return new Plan(List.copyOf(edits),List.copyOf(held),List.copyOf(ids));
    }

    private static Identity inspectField(Found f,List<Use> reads,String sideField,String sideType,boolean target,Set<Tree> touched,List<Span> edits) {
        var u=f.u;
        need(f.el.getKind()==ElementKind.FIELD&&f.el.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))&&
            f.el.getEnclosingElement() instanceof TypeElement enclosing&&!enclosing.getQualifiedName().isEmpty(),
            "Serializer DeferredRegister must be a named owner's private static final field");
        need(f.syntax.getType() instanceof ParameterizedTypeTree pt&&pt.getTypeArguments().size()==1,
            "Serializer DeferredRegister generic type is not explicit");
        var pt=(ParameterizedTypeTree)f.syntax.getType();
        if(!target){
            Tree generic=pt.getTypeArguments().get(0);
            need(typeElement(u,u.trees().getElement(TreePath.getPath(u.tree(),generic)),LEGACY),
                "Original entry type did not resolve to native DataSerializerEntry");
            touched.add(generic);
            edit(u,edits,generic,generic instanceof MemberSelectTree?LEGACY:"DataSerializerEntry",DIRECT+"<?>");
        }
        need(f.syntax.getInitializer() instanceof MethodInvocationTree init&&init.getArguments().size()==2&&
            invoke(u,init,REG,"create",List.of(RESOURCE_KEY,"java.lang.String"),true)&&
            directStaticMethodOwner(u,init,REG),"Expected direct native DeferredRegister.create with the typed registry key");
        var init=(MethodInvocationTree)f.syntax.getInitializer();
        ExpressionTree registry=init.getArguments().get(0);
        var selected=u.trees().getElement(TreePath.getPath(u.tree(),registry));
        need(registry instanceof MemberSelectTree ns&&nativeKey(u,selected,sideField,sideType,target)&&
            typeElement(u,u.trees().getElement(TreePath.getPath(u.tree(),ns.getExpression())),KEYS),
            "Serializer key must be the exact static ForgeRegistries.Keys field, not an evaluated receiver");
        touched.add(registry);
        if(!target){
            int end=end(u,registry);
            edit(u,edits,end-sideField.length(),end,sideField,"ENTITY_DATA_SERIALIZERS");
        }
        String namespace=literal(u,init.getArguments().get(1));
        need(namespace!=null&&namespace.matches("[a-z][a-z0-9_]{1,63}"),"Serializer mod namespace is not a proved unchanged literal");
        var names=new ArrayList<String>();int installed=0;
        for(var r:reads){
            var ru=r.u;var proposal=r.p.getLeaf();var member=r.p.getParentPath();var call=member.getParentPath();
            need(member.getLeaf() instanceof MemberSelectTree s&&s.getExpression()==proposal&&
                call.getLeaf() instanceof MethodInvocationTree invocation&&invocation.getMethodSelect()==s&&
                call.getParentPath().getLeaf() instanceof ExpressionStatementTree,
                "Serializer DeferredRegister or returned RegistryObject escapes its direct native statement");
            if(proposal instanceof MemberSelectTree field){
                need(f.el.getEnclosingElement().equals(ru.trees().getElement(new TreePath(r.p,field.getExpression()))),
                    "Serializer register receiver requires a direct named type, not an evaluated object");
            }
            var invocation=(MethodInvocationTree)call.getLeaf();
            var args=invocation.getArguments();
            if(invoke(ru,invocation,REG,"register",List.of(BUS),false)){
                need(args.get(0) instanceof MethodInvocationTree bus&&directModBus(ru,bus),
                    "Serializer registry must enroll on the exact native FML mod bus");
                installed++;
                continue;
            }
            need(invoke(ru,invocation,REG,"register",List.of("java.lang.String","java.util.function.Supplier"),false),
                "Unproved DeferredRegister use or custom registration method");
            String id=literal(ru,args.get(0));
            need(id!=null&&id.matches("[a-z0-9_./-]+")&&!names.contains(id),"Serializer registration paths must be unique unchanged literals");
            names.add(id);
            need(args.get(1) instanceof LambdaExpressionTree supplier&&supplier.getParameters().isEmpty()&&
                supplier.getBody() instanceof NewClassTree,"Expected a direct nonescaping supplier expression");
            var outer=(NewClassTree)((LambdaExpressionTree)args.get(1)).getBody();
            if(target){
                need(nonNullSerializer(ru,outer),"Target supplier is not a direct non-null native serializer construction");
            }else{
                var ctor=ru.trees().getElement(TreePath.getPath(ru.tree(),outer));
                need(ctor instanceof ExecutableElement x&&owns(ru,x,LEGACY)&&x.getKind()==ElementKind.CONSTRUCTOR&&
                    x.getParameters().size()==1&&type(ru,x.getParameters().get(0).asType(),DIRECT)&&
                    outer.getEnclosingExpression()==null&&outer.getClassBody()==null&&outer.getArguments().size()==1&&
                    outer.getArguments().get(0) instanceof NewClassTree value&&nonNullSerializer(ru,value),
                    "Old wrapper must contain one direct non-null serializer construction; no arbitrary supplier or wrapper identity");
                touched.add(outer.getIdentifier());
                var value=outer.getArguments().get(0);
                int a=start(ru,outer),b=start(ru,value),c=end(ru,value),d=end(ru,outer);
                var head=ru.source().substring(a,b);var tail=ru.source().substring(c,d);
                need(head.matches("new\\s+(?:net\\.minecraftforge\\.registries\\.)?DataSerializerEntry\\s*\\(\\s*")&&
                    tail.matches("\\s*\\)"),"Wrapper constructor trivia is not safe to replay");
                edit(ru,edits,a,b,head,"");
                edit(ru,edits,c,d,tail,"");
            }
        }
        need(installed==1&&!names.isEmpty(),"Private serializer register needs exactly one native mod bus enrollment and at least one closed entry");
        var owner=(TypeElement)f.el.getEnclosingElement();
        return new Identity(u.relativePath(),owner.getQualifiedName()+"#"+f.el.getSimpleName(),namespace,List.copyOf(names));
    }

    private static boolean nonNullSerializer(HistoricJavaAttribution.Unit u,NewClassTree value) {
        if(value.getIdentifier() instanceof ParameterizedTypeTree explicit&&explicit.getTypeArguments().isEmpty()||
            value.getArguments().stream().anyMatch(arg->!(arg instanceof LiteralTree l)||l.getValue()==null))
            return false;
        var expected=u.elements().getTypeElement(DIRECT);
        var actual=u.trees().getTypeMirror(TreePath.getPath(u.tree(),value));
        return typeElement(u,expected,DIRECT)&&actual!=null&&actual.getKind()!=TypeKind.ERROR&&
            u.types().isSubtype(u.types().erasure(actual),u.types().erasure(expected.asType()));
    }
    private static boolean directModBus(HistoricJavaAttribution.Unit u,MethodInvocationTree bus){
        return invoke(u,bus,FML,"getModEventBus",List.of(),false)&&bus.getMethodSelect() instanceof MemberSelectTree s&&
            s.getExpression() instanceof MethodInvocationTree context&&invoke(u,context,FML,"get",List.of(),true)&&
            directStaticMethodOwner(u,context,FML);
    }
    private static boolean directStaticMethodOwner(HistoricJavaAttribution.Unit u,MethodInvocationTree call,String owner){
        return call.getMethodSelect() instanceof MemberSelectTree s&&
            typeElement(u,u.trees().getElement(TreePath.getPath(u.tree(),s.getExpression())),owner);
    }
    private static boolean invoke(HistoricJavaAttribution.Unit u,MethodInvocationTree call,String owner,String name,List<String> params,boolean stat){
        var selected=u.trees().getElement(TreePath.getPath(u.tree(),call.getMethodSelect()));
        if(!(selected instanceof ExecutableElement x)||!owns(u,x,owner)||!x.getSimpleName().contentEquals(name)||
            x.getParameters().size()!=params.size()||call.getArguments().size()!=params.size()||
            x.getModifiers().contains(Modifier.STATIC)!=stat)return false;
        for(int i=0;i<params.size();i++)if(!type(u,x.getParameters().get(i).asType(),params.get(i)))return false;
        return true;
    }
    private static boolean regType(HistoricJavaAttribution.Unit u,TypeMirror mirror,String arg,boolean target){
        return argument(u,mirror,REG) instanceof DeclaredType d&&type(u,d,arg)&&
            (target?d.getTypeArguments().size()==1&&d.getTypeArguments().get(0) instanceof WildcardType w&&
                w.getExtendsBound()==null&&w.getSuperBound()==null:d.getTypeArguments().isEmpty());
    }
    private static boolean nativeKey(HistoricJavaAttribution.Unit u,Element e,String side,String arg,boolean target){
        if(!(e instanceof VariableElement v)||!owns(u,v,KEYS)||!v.getSimpleName().contentEquals(side)||
            !v.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)))return false;
        var nested=argument(u,argument(u,v.asType(),RESOURCE_KEY),"net.minecraft.core.Registry");
        return type(u,nested,arg)&&nested instanceof DeclaredType d&&
            (target?d.getTypeArguments().size()==1&&d.getTypeArguments().get(0) instanceof WildcardType w&&
                w.getExtendsBound()==null&&w.getSuperBound()==null:d.getTypeArguments().isEmpty());
    }
    private static TypeMirror argument(HistoricJavaAttribution.Unit u,TypeMirror m,String owner){
        return m instanceof DeclaredType d&&type(u,m,owner)&&d.getTypeArguments().size()==1?d.getTypeArguments().get(0):null;
    }
    private static boolean type(HistoricJavaAttribution.Unit u,TypeMirror m,String fqn){
        return m instanceof DeclaredType d&&typeElement(u,d.asElement(),fqn);
    }
    private static boolean typeElement(HistoricJavaAttribution.Unit u,Element e,String fqn){
        return e instanceof TypeElement t&&t.getQualifiedName().contentEquals(fqn)&&u.trees().getPath(t)==null;
    }
    private static boolean owns(HistoricJavaAttribution.Unit u,Element e,String owner){
        return typeElement(u,e.getEnclosingElement(),owner);
    }
    private static String literal(HistoricJavaAttribution.Unit u,ExpressionTree tree){
        if(tree instanceof LiteralTree l&&l.getValue() instanceof String x)return x;
        var el=u.trees().getElement(TreePath.getPath(u.tree(),tree));
        return el instanceof VariableElement v&&v.getConstantValue() instanceof String s&&
            (tree instanceof IdentifierTree||tree instanceof MemberSelectTree ms&&
                u.trees().getElement(TreePath.getPath(u.tree(),ms.getExpression())) instanceof TypeElement)?s:null;
    }
    private static int start(HistoricJavaAttribution.Unit u,Tree t){
        return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(),t));
    }
    private static int end(HistoricJavaAttribution.Unit u,Tree t){
        return Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),t));
    }
    private static void edit(HistoricJavaAttribution.Unit u,List<Span> out,Tree t,String before,String after){
        edit(u,out,start(u,t),end(u,t),before,after);
    }
    private static void edit(HistoricJavaAttribution.Unit u,List<Span> out,int a,int b,String before,String after){
        need(a>=0&&b>a&&b<=u.source().length()&&u.source().substring(a,b).equals(before),
            "Original serializer compatibility span cannot replay exactly");
        out.add(new Span(u.relativePath(),u.sourceSha(),a,b,before,after));
    }
    private static Hold hold(HistoricJavaAttribution.Unit u,Tree t,String why){
        return new Hold(u.relativePath(),u.tree().getLineMap().getLineNumber(start(u,t)),why);
    }
    private static void need(boolean ok,String why){if(!ok)throw new Rejection(why);}
}
