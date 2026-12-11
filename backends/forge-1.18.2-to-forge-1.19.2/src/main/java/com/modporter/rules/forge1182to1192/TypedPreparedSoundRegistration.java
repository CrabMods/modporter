package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Narrow old-side proof: stock prepared SoundEvents eagerly built in their own Mod entry point. */
final class TypedPreparedSoundRegistration {
    private static final String SOUND="net.minecraft.sounds.SoundEvent";
    private static final String LOCATION="net.minecraft.resources.ResourceLocation";
    private static final String OLD_EVENT="net.minecraftforge.event.RegistryEvent.Register";
    private static final String FORGE_REGISTRY="net.minecraftforge.registries.IForgeRegistry";
    private static final String ENTRY="net.minecraftforge.registries.ForgeRegistryEntry";
    private static final String MOD="net.minecraftforge.fml.common.Mod";
    private static final String SUBSCRIBER=MOD+".EventBusSubscriber";
    private static final String SUBSCRIBE="net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String BUS=SUBSCRIBER+".Bus";

    record Span(int start,int end,String before,String after) {}
    record Plan(String file,String sourceSha,String owner,String callback,List<String> registrationOrder,List<Span> spans) {}
    private record Factory(ExecutableElement element,Span legacyPreset) {}

    static List<Plan> inspect(List<HistoricJavaAttribution.Unit> units) {
        var plans=new ArrayList<Plan>();
        var acceptedInitializers=Collections.newSetFromMap(new IdentityHashMap<MethodInvocationTree,Boolean>());
        var closedFactories=new HashSet<ExecutableElement>();
        var closedCallbacks=new HashSet<ExecutableElement>();
        var closedFields=new HashSet<Element>();
        var registeredFieldReads=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
        for(var unit:units) for(var d:unit.tree().getTypeDecls()) {
            if(!(d instanceof ClassTree declaration)) continue;
            var path=TreePath.getPath(unit.tree(),declaration);
            var symbol=unit.trees().getElement(path);
            if(!(symbol instanceof TypeElement owner)) continue;
            var methods=declaration.getMembers().stream().filter(MethodTree.class::isInstance).map(MethodTree.class::cast).toList();
            var relevant=methods.stream().filter(m->{
                var e=unit.trees().getElement(new TreePath(path,m));
                return e instanceof ExecutableElement x && x.getParameters().stream().anyMatch(p -> eventCarriesSound(unit,p.asType()));
            }).toList();
            if(relevant.isEmpty()) continue;
            require(relevant.size()==1 && owner.getModifiers().contains(Modifier.FINAL),"open sound registration owner");
            var ownMod=annotation(unit,owner,MOD);
            var listener=annotation(unit,owner,SUBSCRIBER);
            require(ownMod!=null && listener!=null,"producer must be the annotated native mod entry point");
            var modId=value(unit,ownMod,"value");
            require(modId instanceof String id && id.matches("[a-z][a-z0-9_]{1,63}")
                && modId.equals(value(unit,listener,"modid")),"producer namespace not bound to subscriber");
            var bus=value(unit,listener,"bus");
            require(bus instanceof VariableElement b && b.getKind()==ElementKind.ENUM_CONSTANT &&
                b.getSimpleName().contentEquals("MOD") && nativeOwner(unit,b,BUS),"sound callback not on Forge MOD bus");
            var factories=methods.stream().map(m->factory(unit,new TreePath(path,m),m,modId)).filter(Objects::nonNull).toList();
            require(factories.size()==1,"prepared sound factory not closed");
            var factory=factories.get(0);
            var fields=new LinkedHashSet<Element>();
            var ids=new HashSet<String>();
            for(var item:declaration.getMembers()) {
                if(!(item instanceof VariableTree field)) continue;
                var fp=new TreePath(path,field);
                var fe=unit.trees().getElement(fp);
                if(fe==null || !nativeType(unit,fe.asType(),SOUND)) continue;
                require(fe.getKind()==ElementKind.FIELD &&
                    fe.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL)),
                    "public, mutable, or non-static SoundEvent field can be observed externally");
                require(field.getInitializer() instanceof MethodInvocationTree,"non-inline prepared field initializer");
                var init=(MethodInvocationTree)field.getInitializer();
                var ip=new TreePath(fp,init);
                require(factory.element.equals(unit.trees().getElement(new TreePath(ip,init.getMethodSelect())))
                    && init.getMethodSelect() instanceof IdentifierTree && init.getArguments().size()==1
                    && init.getArguments().get(0) instanceof LiteralTree lit && lit.getValue() instanceof String name
                    && name.matches("[a-z0-9._/-]+") && ids.add(name),"unknown, duplicate, or nonlocal prepared sound ID");
                require(fields.add(fe)&&closedFields.add(fe),"duplicate prepared stock field");
                acceptedInitializers.add(init);
            }
            require(!fields.isEmpty(),"no closed prepared sound fields");
            var listenerTree=relevant.get(0);
            var listenerPath=new TreePath(path,listenerTree);
            var ex=(ExecutableElement)unit.trees().getElement(listenerPath);
            require(ex.getParameters().size()==1 && ex.getReturnType().getKind()==TypeKind.VOID &&
                ex.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) &&
                !ex.getModifiers().contains(Modifier.SYNCHRONIZED) && !ex.isVarArgs() &&
                annotation(unit,ex,SUBSCRIBE)!=null && listenerTree.getBody()!=null,
                "unsupported native MOD event declaration");
            require(closedFactories.add(factory.element) && closedCallbacks.add(ex),"duplicate producer or callback owner");
            var event=ex.getParameters().get(0);
            var body=listenerTree.getBody();
            var bp=new TreePath(listenerPath,body);
            var seen=new LinkedHashSet<Element>();
            var spans=new ArrayList<Span>();
            spans.add(factory.legacyPreset);
            for(var imported:unit.tree().getImports()) {
                if(imported.isStatic() || !imported.getQualifiedIdentifier().toString().equals("net.minecraftforge.event.RegistryEvent")) continue;
                var ip=TreePath.getPath(unit.tree(),imported);
                var ownerType=unit.trees().getElement(new TreePath(ip,imported.getQualifiedIdentifier()));
                require(ownerType instanceof TypeElement importedType
                    && importedType.getQualifiedName().contentEquals("net.minecraftforge.event.RegistryEvent")
                    && unit.trees().getPath(importedType)==null,"foreign historic RegistryEvent import");
                spans.add(span(unit,start(unit,imported),end(unit,imported),""));
            }
            var type=listenerTree.getParameters().get(0).getType();
            spans.add(span(unit,start(unit,type),end(unit,type),"net.minecraftforge.registries.RegisterEvent"));
            int opening=start(unit,body);
            require(unit.source().charAt(opening)=='{',"native callback block brace not found");
            spans.add(span(unit,opening,opening+1,"{\n        if ("+event.getSimpleName()+
                ".getRegistryKey() != net.minecraftforge.registries.ForgeRegistries.Keys.SOUND_EVENTS) return;"));
            for(var statement:body.getStatements()){
                require(statement instanceof ExpressionStatementTree,"non-registration callback action");
                var statementPath=new TreePath(bp,statement);
                var expression=((ExpressionStatementTree)statement).getExpression();
                require(expression instanceof MethodInvocationTree,"non-native registration statement");
                var ep=new TreePath(statementPath,expression);
                var invoke=(MethodInvocationTree)expression;
                require(invoke.getMethodSelect() instanceof MemberSelectTree
                    && invoke.getArguments().size()==1 && invoke.getArguments().get(0) instanceof IdentifierTree,
                    "dynamic expression or non-entry native registration");
                var field=unit.trees().getElement(new TreePath(ep,invoke.getArguments().get(0)));
                require(fields.contains(field) && seen.add(field),"foreign or repeated sound registration");
                registeredFieldReads.add(invoke.getArguments().get(0));
                var call=(MemberSelectTree)invoke.getMethodSelect();
                var callPath=new TreePath(ep,call);
                require(call.getIdentifier().contentEquals("register")
                    && nativeOwner(unit,unit.trees().getElement(callPath),FORGE_REGISTRY)
                    && call.getExpression() instanceof MethodInvocationTree,"wrong register owner");
                var registry=(MethodInvocationTree)call.getExpression();
                var rp=new TreePath(callPath,registry);
                require(registry.getMethodSelect() instanceof MemberSelectTree && registry.getArguments().isEmpty(),"dynamic stock event receiver");
                var select=(MemberSelectTree)registry.getMethodSelect();
                var sp=new TreePath(rp,select);
                require(select.getIdentifier().contentEquals("getRegistry") && nativeOwner(unit,unit.trees().getElement(sp),OLD_EVENT)
                    && event.equals(unit.trees().getElement(new TreePath(sp,select.getExpression()))),"foreign event receiver");
                var name=field.getSimpleName().toString();
                spans.add(span(unit,start(unit,invoke),end(unit,invoke),event.getSimpleName()
                    +".<net.minecraft.sounds.SoundEvent>getForgeRegistry().register(new net.minecraft.resources.ResourceLocation("
                    +name+".getLocation().toString()), "+name+")"));
            }
            require(seen.equals(fields),"incomplete prepared sound registration set");
            plans.add(new Plan(unit.relativePath(),unit.sourceSha(),owner.getQualifiedName().toString(),
                ex.getSimpleName().toString(),seen.stream().map(x->x.getSimpleName().toString()).toList(),List.copyOf(spans)));
        }
        if(!plans.isEmpty()) for(var unit:units) new TreePathScanner<Void,Void>() {
            @Override public Void visitIdentifier(IdentifierTree identifier,Void ignored) {
                require(!closedFields.contains(unit.trees().getElement(getCurrentPath()))||registeredFieldReads.contains(identifier),
                    "prepared sound field observed outside its exact stock registration");
                return super.visitIdentifier(identifier,ignored);
            }
            @Override public Void visitMemberSelect(MemberSelectTree selector,Void ignored) {
                require(!closedFields.contains(unit.trees().getElement(getCurrentPath()))||registeredFieldReads.contains(selector),
                    "prepared sound field observed outside its exact stock registration");
                return super.visitMemberSelect(selector,ignored);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree call,Void ignored) {
                var selected=unit.trees().getElement(new TreePath(getCurrentPath(),call.getMethodSelect()));
                require(!closedCallbacks.contains(selected),"authored direct call to native sound callback");
                require(!closedFactories.contains(selected)||acceptedInitializers.contains(call),"prepared sound factory called outside proved initializers");
                return super.visitMethodInvocation(call,ignored);
            }
            @Override public Void visitMemberReference(MemberReferenceTree reference,Void ignored) {
                var selected=unit.trees().getElement(getCurrentPath());
                require(!closedCallbacks.contains(selected)&&!closedFactories.contains(selected),"prepared sound producer/callback escapes through a method reference");
                return super.visitMemberReference(reference,ignored);
            }
        }.scan(unit.tree(),null);
        return List.copyOf(plans);
    }

    private static Factory factory(HistoricJavaAttribution.Unit u,TreePath path,MethodTree m,Object expectedMod) {
        var symbol=u.trees().getElement(path);
        if(!(symbol instanceof ExecutableElement ex) || !nativeType(u,ex.getReturnType(),SOUND)
            || !ex.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC)))return null;
        if(ex.getParameters().size()!=1 || !nativeType(u,ex.getParameters().get(0).asType(),"java.lang.String")
            || m.getBody()==null || m.getBody().getStatements().size()!=2)return null;
        var p=ex.getParameters().get(0);
        var bp=new TreePath(path,m.getBody());
        if(!(m.getBody().getStatements().get(0) instanceof VariableTree local) ||
            !(m.getBody().getStatements().get(1) instanceof ReturnTree ret))return null;
        var lp=new TreePath(bp,local);
        var localSymbol=u.trees().getElement(lp);
        if(!(localSymbol instanceof VariableElement v) || !v.getModifiers().contains(Modifier.FINAL) ||
            !nativeType(u,v.asType(),LOCATION) || !(local.getInitializer() instanceof NewClassTree key))return null;
        var kp=new TreePath(lp,key);
        if(!nativeOwner(u,u.trees().getElement(kp),LOCATION) || key.getArguments().size()!=2 ||
            key.getClassBody()!=null || key.getEnclosingExpression()!=null)return null;
        var namespace=key.getArguments().get(0);
        boolean sameNamespace=namespace instanceof LiteralTree literal && expectedMod.equals(literal.getValue());
        if(!sameNamespace) {
            var ns=u.trees().getElement(new TreePath(kp,namespace));
            sameNamespace=ns instanceof VariableElement field && expectedMod.equals(field.getConstantValue())
                && field.getEnclosingElement().equals(ex.getEnclosingElement());
        }
        if(!sameNamespace || !p.equals(u.trees().getElement(new TreePath(kp,key.getArguments().get(1)))))return null;
        var rp=new TreePath(bp,ret);
        if(!(ret.getExpression() instanceof MethodInvocationTree preset))return null;
        var pp=new TreePath(rp,preset);
        if(!(preset.getMethodSelect() instanceof MemberSelectTree sel) ||
            !sel.getIdentifier().contentEquals("setRegistryName") || preset.getArguments().size()!=1 ||
            !v.equals(u.trees().getElement(new TreePath(pp,preset.getArguments().get(0)))))return null;
        var sp=new TreePath(pp,sel);
        if(!nativeOwner(u,u.trees().getElement(sp),ENTRY) || !(sel.getExpression() instanceof NewClassTree ctor))return null;
        var cp=new TreePath(sp,ctor);
        if(!nativeOwner(u,u.trees().getElement(cp),SOUND) || ctor.getArguments().size()!=1 ||
            ctor.getClassBody()!=null || ctor.getEnclosingExpression()!=null ||
            !v.equals(u.trees().getElement(new TreePath(cp,ctor.getArguments().get(0)))))return null;
        return new Factory(ex,span(u,end(u,ctor),end(u,preset),""));
    }

    private static boolean eventCarriesSound(HistoricJavaAttribution.Unit u,TypeMirror type) {
        return nativeType(u,type,OLD_EVENT) && type instanceof DeclaredType d && d.getTypeArguments().size()==1 &&
            nativeType(u,d.getTypeArguments().get(0),SOUND);
    }
    private static AnnotationMirror annotation(HistoricJavaAttribution.Unit u,Element e,String kind){
        return e.getAnnotationMirrors().stream().filter(a->nativeType(u,a.getAnnotationType(),kind)).findFirst().orElse(null);
    }
    private static Object value(HistoricJavaAttribution.Unit u,AnnotationMirror a,String name){
        return u.elements().getElementValuesWithDefaults(a).entrySet().stream()
            .filter(e->e.getKey().getSimpleName().contentEquals(name)).map(e->e.getValue().getValue()).findFirst().orElse(null);
    }
    private static boolean nativeOwner(HistoricJavaAttribution.Unit u,Element e,String name){
        return e!=null && e.getEnclosingElement() instanceof TypeElement t && t.getQualifiedName().contentEquals(name)
            && u.trees().getPath(t)==null;
    }
    private static boolean nativeType(HistoricJavaAttribution.Unit u,TypeMirror e,String name){
        return e instanceof DeclaredType d && d.asElement() instanceof TypeElement t && t.getQualifiedName().contentEquals(name)
            && u.trees().getPath(t)==null;
    }
    private static int start(HistoricJavaAttribution.Unit u,Tree tree){return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(),tree));}
    private static int end(HistoricJavaAttribution.Unit u,Tree tree){return Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(),tree));}
    private static Span span(HistoricJavaAttribution.Unit u,int start,int end,String after){
        require(start>=0 && start<=end && end<=u.source().length(),"invalid original sound source span");
        var before=u.source().substring(start,end);
        require(!before.contains("/*") && !before.contains("//"),"comments inside generated sound source span");
        return new Span(start,end,before,after);
    }
    private static void require(boolean ok,String why){if(!ok)throw new IllegalArgumentException(why);}
}
