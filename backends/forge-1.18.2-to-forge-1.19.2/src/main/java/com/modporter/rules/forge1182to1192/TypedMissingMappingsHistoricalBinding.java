package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Validates the old publisher callback and the exact loop/projection source scope. */
final class TypedMissingMappingsHistoricalBinding {
    private static final String EVENT = "net.minecraftforge.event.RegistryEvent.MissingMappings";
    private static final String MAPPING = EVENT+".Mapping";
    private static final String SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String SUBSCRIBER = "net.minecraftforge.fml.common.Mod.EventBusSubscriber";
    private static final String BUS = SUBSCRIBER+".Bus";
    private static final Map<String,String> KEYS=Map.of(
        "net.minecraft.world.item.Item","ITEMS",
        "net.minecraft.world.level.block.Block","BLOCKS",
        "net.minecraft.world.entity.EntityType","ENTITY_TYPES");
    private static final Set<String> NATIVE_ACTIONS=Set.of("ignore","warn","fail","remap");

    record Site(String path,long callStart,String keyField) {}

    static List<Site> inspect(List<HistoricJavaAttribution.Unit> units) {
        var sites=new ArrayList<Site>();
        for(var unit:units) new TreePathScanner<Void,Void>() {
            @Override public Void visitMethod(MethodTree method,Void ignored) {
                var mp=getCurrentPath();
                var symbol=unit.trees().getElement(mp);
                if(!(symbol instanceof ExecutableElement executable)) return super.visitMethod(method,ignored);
                boolean legacy=executable.getParameters().stream().anyMatch(p -> declared(p.asType(),EVENT));
                if(!legacy) return super.visitMethod(method,ignored);
                require(executable.getParameters().size()==1 && executable.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                    && !executable.getModifiers().contains(Modifier.SYNCHRONIZED) && !executable.isVarArgs()
                    && executable.getReturnType().getKind()==TypeKind.VOID && method.getBody()!=null);
                require(annotation(unit,executable,SUBSCRIBE)!=null);
                var container=executable.getEnclosingElement();
                require(container instanceof TypeElement type && type.getNestingKind()==NestingKind.TOP_LEVEL);
                var subscriber=annotation(unit,container,SUBSCRIBER);
                require(subscriber!=null);
                var bus=unit.elements().getElementValuesWithDefaults(subscriber).entrySet().stream()
                    .filter(x -> x.getKey().getSimpleName().contentEquals("bus"))
                    .map(x -> x.getValue().getValue()).findFirst().orElse(null);
                require(bus instanceof VariableElement b && b.getKind()==ElementKind.ENUM_CONSTANT
                    && b.getSimpleName().contentEquals("FORGE") && binaryOwner(unit,b,BUS));
                var p=executable.getParameters().get(0);
                var key=eventKey(unit,p.asType(),EVENT);
                var bp=new TreePath(mp,method.getBody());
                require(method.getBody().getStatements().size()==1 && method.getBody().getStatements().get(0) instanceof EnhancedForLoopTree);
                var loop=(EnhancedForLoopTree)method.getBody().getStatements().get(0);
                var lp=new TreePath(bp,loop);
                var local=unit.trees().getElement(new TreePath(lp,loop.getVariable()));
                require(local instanceof VariableElement && eventKey(unit,local.asType(),MAPPING).equals(key));
                require(loop.getExpression() instanceof MethodInvocationTree);
                var call=(MethodInvocationTree)loop.getExpression();
                var cp=new TreePath(lp,call);
                require(call.getArguments().isEmpty() && call.getMethodSelect() instanceof MemberSelectTree);
                var select=(MemberSelectTree)call.getMethodSelect();
                var sp=new TreePath(cp,select);
                require(select.getIdentifier().contentEquals("getAllMappings") && binaryOwner(unit,unit.trees().getElement(sp),EVENT)
                    && p.equals(unit.trees().getElement(new TreePath(sp,select.getExpression()))));
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitLambdaExpression(LambdaExpressionTree lambda,Void ignored) {
                        throw new IllegalArgumentException("Missing-mappings callback can escape through a lambda");
                    }
                    @Override public Void visitClass(ClassTree type,Void ignored) {
                        throw new IllegalArgumentException("Missing-mappings callback can escape through a nested class");
                    }
                    @Override public Void visitIdentifier(IdentifierTree id,Void ignored) {
                        var path=getCurrentPath();
                        var e=unit.trees().getElement(path);
                        require(!p.equals(e));
                        if(local.equals(e)) {
                            var parent=path.getParentPath();
                            require(parent.getLeaf() instanceof MemberSelectTree select && select.getExpression()==id);
                            var member=unit.trees().getElement(parent);
                            require(binaryOwner(unit,member,MAPPING));
                            if(member.getKind()==ElementKind.FIELD) require(member.getSimpleName().contentEquals("key"));
                            else {
                                var use=parent.getParentPath().getLeaf();
                                require(member.getKind()==ElementKind.METHOD && use instanceof MethodInvocationTree invocation
                                    && invocation.getMethodSelect()==parent.getLeaf()
                                    && NATIVE_ACTIONS.contains(member.getSimpleName().toString()));
                            }
                        }
                        return super.visitIdentifier(id,ignored);
                    }
                }.scan(new TreePath(lp,loop.getStatement()),null);
                long start=unit.trees().getSourcePositions().getStartPosition(unit.tree(),call);
                require(start>=0);
                sites.add(new Site(unit.relativePath(),start,key));
                return super.visitMethod(method,ignored);
            }
        }.scan(unit.tree(),null);
        return List.copyOf(sites);
    }

    private static String eventKey(HistoricJavaAttribution.Unit unit,TypeMirror type,String owner) {
        require(declared(type,owner));
        var t=(DeclaredType)type;
        require(unit.trees().getPath(t.asElement())==null && t.getTypeArguments().size()==1
            && t.getTypeArguments().get(0) instanceof DeclaredType);
        var value=(DeclaredType)t.getTypeArguments().get(0);
        require(value.asElement() instanceof TypeElement && unit.trees().getPath(value.asElement())==null);
        var key=KEYS.get(((TypeElement)value.asElement()).getQualifiedName().toString());
        require(key!=null && (key.equals("ENTITY_TYPES")
            ? value.getTypeArguments().size()==1 && value.getTypeArguments().get(0) instanceof WildcardType w
                && w.getExtendsBound()==null && w.getSuperBound()==null
            : value.getTypeArguments().isEmpty()));
        return key;
    }

    private static AnnotationMirror annotation(HistoricJavaAttribution.Unit unit,Element site,String owner) {
        return site.getAnnotationMirrors().stream().filter(a -> declared(a.getAnnotationType(),owner)
            && unit.trees().getPath(a.getAnnotationType().asElement())==null).findFirst().orElse(null);
    }

    private static boolean declared(TypeMirror t,String name) {
        return t instanceof DeclaredType declared && declared.asElement() instanceof TypeElement owner
            && owner.getQualifiedName().contentEquals(name);
    }

    private static boolean binaryOwner(HistoricJavaAttribution.Unit unit,Element e,String name) {
        return e!=null && e.getEnclosingElement() instanceof TypeElement owner
            && owner.getQualifiedName().contentEquals(name) && unit.trees().getPath(owner)==null;
    }

    private static void require(boolean ok) {
        if(!ok) throw new IllegalArgumentException("Historical missing-mappings listener shape or Forge event bus not proved");
    }
}
