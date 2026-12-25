package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.*;

/** An exact native type/package move; not a recipe or predicate-builder ABI adapter. */
final class NeoBackportItemPredicateOwner {
    static final String SOURCE = "net.minecraft.advancements.criterion.ItemPredicate";
    private static final String SOURCE_PACKAGE = "net.minecraft.advancements.criterion";
    private static final String TARGET_PACKAGE = "net.minecraft.advancements.critereon";
    private static final String NAME = "ItemPredicate";

    private NeoBackportItemPredicateOwner() {}

    record Edit(int offset, String before, String after) {}

    static List<Edit> edits(String source, CompilationUnit unit) {
        var original = unit.getImports().stream().filter(i -> !i.isStatic() && !i.isAsterisk() &&
            i.getNameAsString().equals(SOURCE)).toList();
        require(original.size() <= 1, "duplicated native import");
        require(unit.getImports().stream().noneMatch(i -> i.isAsterisk() &&
            (i.getNameAsString().equals(SOURCE_PACKAGE) || i.getNameAsString().equals(TARGET_PACKAGE))),
            "wildcard criterion import has no single versioned type bound");
        require(unit.getImports().stream().noneMatch(i -> i.isStatic() &&
            (i.getNameAsString().equals(SOURCE) || i.getNameAsString().startsWith(SOURCE+"."))),
            "static criterion imports need their own source/target member evidence");
        if (!original.isEmpty()) {
            require(unit.getImports().stream().noneMatch(i -> !i.isStatic() && !i.isAsterisk() &&
                !i.getNameAsString().equals(SOURCE) && i.getName().getIdentifier().equals(NAME)),
                "competing ItemPredicate import");
            require(unit.findAll(TypeDeclaration.class).stream().noneMatch(t -> t.getNameAsString().equals(NAME)) &&
                unit.findAll(TypeParameter.class).stream().noneMatch(t -> t.getNameAsString().equals(NAME)),
                "shadowed imported ItemPredicate type");
        }
        var owners = new ArrayList<Node>();
        original.forEach(i -> owners.add(i.getName()));
        for (var t : unit.findAll(ClassOrInterfaceType.class))
            if (t.getNameWithScope().equals(SOURCE)) owners.add(t);
        // A qualified expression can denote a value or a static member; do not move either without proof.
        require(unit.findAll(FieldAccessExpr.class).stream().noneMatch(e -> e.toString().equals(SOURCE)) &&
            unit.findAll(MethodCallExpr.class).stream().noneMatch(e -> e.getScope().map(x -> x.toString().equals(SOURCE)).orElse(false)) &&
            unit.findAll(MethodReferenceExpr.class).stream().noneMatch(e -> e.getScope().toString().equals(SOURCE)),
            "qualified criterion expression needs a versioned member proof");
        if (owners.isEmpty()) return List.of();
        require(unit.getPackageDeclaration().map(p -> !(p.getNameAsString().equals("net") ||
            p.getNameAsString().startsWith("net.minecraft"))).orElse(true), "native ItemPredicate ownership is not isolated");
        require(unit.getImports().stream().noneMatch(i -> i.getName().getIdentifier().equals("net")) &&
            unit.findAll(SimpleName.class).stream().noneMatch(n -> n.asString().equals("net") &&
                n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof Parameter ||
                    p instanceof TypeDeclaration<?> || p instanceof TypeParameter || p instanceof EnumConstantDeclaration)
                    .orElse(false)), "native ItemPredicate package root is shadowed");
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (int n=0;n<source.length();n++) {
            char c=source.charAt(n);
            if (c=='\n' || c=='\r' && (n+1==source.length() || source.charAt(n+1)!='\n')) starts.add(n+1);
        }
        var result = new TreeMap<Integer,Edit>();
        for (var node : owners) {
            var p = node.getBegin().orElseThrow();
            int start = starts.get(p.line-1)+p.column-1;
            require(start >= 0 && source.startsWith(SOURCE,start),
                "criterion owner is not an exact contiguous native token");
            int offset = start + "net.minecraft.advancements.".length();
            result.put(offset,new Edit(offset,"criterion","critereon"));
        }
        return List.copyOf(result.values());
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
