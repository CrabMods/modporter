package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;

/** Closed source selector: no Java value expression is removed or added to an argument list. */
final class SharedPredicateBinding {
    static final String NATIVE = "net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate";
    static final String RUNTIME = "com.modporter.compat.forge1192.predicate.LegacyBlockPredicates";
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String OFFSET = "net.minecraft.core.Vec3i";

    record Site(String path, String sha, int start, int end, String before, String block, String offset) {}

    static List<Site> prove(List<HistoricJavaAttribution.Unit> units, boolean target) {
        var hits = new ArrayList<Site>();
        for (var unit : units) {
            var api = target ? RUNTIME : NATIVE;
            var owner = unit.elements().getTypeElement(api);
            if (owner == null || unit.trees().getPath(owner) != null)
                throw new IllegalArgumentException("Missing trusted binary predicate owner " + api);
            new TreePathScanner<Void, Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                    var call = getCurrentPath();
                    if (!(unit.trees().getElement(call) instanceof ExecutableElement m) ||
                            !owner.equals(m.getEnclosingElement()) ||
                            !m.getSimpleName().contentEquals("matchesBlock") ||
                            !m.getModifiers().contains(Modifier.STATIC) ||
                            !m.getReturnType().toString().equals(NATIVE) ||
                            !m.getParameters().stream().map(x -> x.asType().toString()).toList()
                                  .equals(List.of(BLOCK, OFFSET))) {
                        return super.visitMethodInvocation(node, unused);
                    }
                    if (!(node.getMethodSelect() instanceof MemberSelectTree select) ||
                            !node.getTypeArguments().isEmpty() || node.getArguments().size() != 2 ||
                            !owner.equals(unit.trees().getElement(new TreePath(
                                new TreePath(call, select), select.getExpression()))))
                        throw new IllegalArgumentException("Predicate selector is not the native binary type name");
                    var p = unit.trees().getSourcePositions();
                    int start = Math.toIntExact(p.getStartPosition(unit.tree(), select.getExpression()));
                    int end = Math.toIntExact(p.getEndPosition(unit.tree(), select.getExpression()));
                    var source = unit.source();
                    if (start < 0 || end <= start) throw new IllegalArgumentException("Missing exact predicate source span");
                    var before = source.substring(start, end);
                    if (!(before.equals(api) || before.equals("BlockPredicate")))
                        throw new IllegalArgumentException("Predicate type selector has unsupported spelling");
                    var args = node.getArguments().stream().map(a -> {
                        int a0 = Math.toIntExact(p.getStartPosition(unit.tree(), a));
                        int a1 = Math.toIntExact(p.getEndPosition(unit.tree(), a));
                        if (a0 < 0 || a1 <= a0) throw new IllegalArgumentException("Missing exact predicate operand span");
                        return source.substring(a0, a1);
                    }).toList();
                    hits.add(new Site(unit.relativePath(), unit.sourceSha(), start, end, before, args.get(0), args.get(1)));
                    return super.visitMethodInvocation(node, unused);
                }

                @Override public Void visitMemberReference(com.sun.source.tree.MemberReferenceTree node, Void unused) {
                    var resolved = unit.trees().getElement(getCurrentPath());
                    if (resolved instanceof ExecutableElement m && owner.equals(m.getEnclosingElement()) &&
                            m.getSimpleName().contentEquals("matchesBlock"))
                        throw new IllegalArgumentException("Predicate method reference changes observable serialized owner");
                    return super.visitMemberReference(node, unused);
                }
            }.scan(unit.tree(), null);
        }
        return List.copyOf(hits);
    }
}
