package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import java.util.*;

/** Re-attributes emitted qualifiers against the actual target SDK and admitted bridge. */
final class TypedClientKeyBindingTarget {
    private static final String BRIDGE="com.modporter.compat.forge1192.client.LegacyClientKeyBindings";
    private static final String KEY="net.minecraft.client.KeyMapping";
    record Site(String file,long start) {}

    static void verify(List<HistoricJavaAttribution.Unit> units,List<Site> expected){
        var all=new HashMap<String,Set<Long>>();
        for(var site:expected) require(all.computeIfAbsent(site.file(),key->new HashSet<>()).add(site.start()));
        for(var u:units) {
            var offsets=all.get(u.relativePath());
            if(offsets==null)continue;
            new TreePathScanner<Void,Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree tree,Void ignored){
                    long start=u.trees().getSourcePositions().getStartPosition(u.tree(),tree);
                    if(offsets.remove(start)){
                        require(tree.getArguments().size()==1&&tree.getMethodSelect() instanceof MemberSelectTree);
                        var member=(MemberSelectTree)tree.getMethodSelect();
                        var path=new TreePath(getCurrentPath(),member);
                        var resolved=u.trees().getElement(path);
                        var qualifier=u.trees().getElement(new TreePath(path,member.getExpression()));
                        require(resolved instanceof ExecutableElement method && qualifier instanceof TypeElement owner &&
                            method.getEnclosingElement().equals(owner) && owner.getQualifiedName().contentEquals(BRIDGE) &&
                            u.trees().getPath(owner)==null && method.getSimpleName().contentEquals("registerKeyBinding") &&
                            method.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.SYNCHRONIZED,Modifier.STATIC)) &&
                            method.getReturnType().getKind()==TypeKind.VOID && method.getParameters().size()==1 &&
                            method.getParameters().get(0).asType() instanceof DeclaredType d &&
                            d.asElement() instanceof TypeElement key && key.getQualifiedName().contentEquals(KEY) &&
                            u.trees().getPath(key)==null);
                    }
                    return super.visitMethodInvocation(tree,ignored);
                }
            }.scan(u.tree(),null);
        }
        require(all.values().stream().allMatch(Set::isEmpty));
    }
    private static void require(boolean b){
        if(!b)throw new IllegalArgumentException("target client key binding no longer selects the exact shared client method");
    }
}
