package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Target-side proof for the sites that the historical scanner authorizes. Never writes a source. */
final class TypedMissingMappingsTargetBinding {
    private static final String EVENT = "net.minecraftforge.registries.MissingMappingsEvent";
    private static final String KEYS = "net.minecraftforge.registries.ForgeRegistries.Keys";
    private static final String KEY = "net.minecraft.resources.ResourceKey";
    private static final String REGISTRY = "net.minecraft.core.Registry";
    private static final Map<String,String> VALUES = Map.of(
        "ITEMS", "net.minecraft.world.item.Item",
        "BLOCKS", "net.minecraft.world.level.block.Block",
        "ENTITY_TYPES", "net.minecraft.world.entity.EntityType");

    record Site(String path, long callStart, String keyField) {}

    static void verify(List<HistoricJavaAttribution.Unit> units, Collection<Site> sites) {
        Map<String,Map<Long,Site>> expected = new HashMap<>();
        for (Site site : sites) {
            require(VALUES.containsKey(site.keyField));
            require(expected.computeIfAbsent(site.path,p -> new HashMap<>()).put(site.callStart,site)==null);
        }
        for (var unit : units) {
            var local=expected.get(unit.relativePath());
            if (local==null || local.isEmpty()) continue;
            new TreePathScanner<Void,Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree call, Void ignored) {
                    var start=unit.trees().getSourcePositions().getStartPosition(unit.tree(), call);
                    var site=local.remove(start);
                    if(site!=null) {
                        var path=getCurrentPath();
                        require(call.getArguments().size()==1 && call.getMethodSelect() instanceof MemberSelectTree);
                        var intrinsic=unit.trees().getElement(new TreePath(path,call.getMethodSelect()));
                        require(intrinsic instanceof ExecutableElement method
                            && method.getSimpleName().contentEquals("getAllMappings")
                            && method.getParameters().size()==1 && binaryOwner(unit,method,EVENT));
                        var key=unit.trees().getElement(new TreePath(path,call.getArguments().get(0)));
                        require(key instanceof VariableElement v && key.getKind()==ElementKind.FIELD
                            && v.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))
                            && v.getSimpleName().contentEquals(site.keyField) && binaryOwner(unit,v,KEYS));
                        require(key.asType() instanceof DeclaredType kt && named(unit,kt, KEY)
                            && kt.getTypeArguments().size()==1
                            && kt.getTypeArguments().get(0) instanceof DeclaredType r && named(unit,r, REGISTRY)
                            && r.getTypeArguments().size()==1
                            && r.getTypeArguments().get(0) instanceof DeclaredType value
                            && named(unit,value, VALUES.get(site.keyField))
                            && (site.keyField.equals("ENTITY_TYPES")
                                ? value.getTypeArguments().size()==1 && value.getTypeArguments().get(0) instanceof WildcardType any
                                    && any.getExtendsBound()==null && any.getSuperBound()==null
                                : value.getTypeArguments().isEmpty()));
                    }
                    return super.visitMethodInvocation(call,ignored);
                }
            }.scan(unit.tree(),null);
        }
        require(expected.values().stream().allMatch(Map::isEmpty));
    }

    private static boolean binaryOwner(HistoricJavaAttribution.Unit unit,Element member,String name) {
        return member.getEnclosingElement() instanceof TypeElement owner
            && owner.getQualifiedName().contentEquals(name) && unit.trees().getPath(owner)==null;
    }

    private static boolean named(HistoricJavaAttribution.Unit unit,DeclaredType type,String name) {
        return type.asElement() instanceof TypeElement owner && owner.getQualifiedName().contentEquals(name)
            && unit.trees().getPath(owner)==null;
    }

    private static void require(boolean ok) {
        if(!ok) throw new IllegalArgumentException("Target missing-mappings site has an unproved registration key or callback owner");
    }
}
