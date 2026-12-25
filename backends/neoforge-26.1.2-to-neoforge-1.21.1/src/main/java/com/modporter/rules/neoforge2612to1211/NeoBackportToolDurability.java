package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class NeoBackportToolDurability {
    private static final String MODERN = "net.minecraft.world.item.ToolMaterial";
    private static final String OLD = "net.minecraft.world.item.Tiers";
    private static final Set<String> COMMON = Set.of("WOOD","STONE","IRON","DIAMOND","GOLD","NETHERITE");
    private NeoBackportToolDurability() {}

    static List<NeoBackportItemPredicateOwner.Edit> edits(String source, CompilationUnit unit) {
        var imports = unit.getImports().stream().filter(i -> !i.isAsterisk() && !i.isStatic()
            && i.getNameAsString().equals(MODERN)).toList();
        boolean simple = imports.size()==1;
        var calls = unit.findAll(MethodCallExpr.class).stream()
            .filter(c -> c.getNameAsString().equals("durability") &&
                c.getScope().filter(e -> e.isFieldAccessExpr() &&
                    owner(e.asFieldAccessExpr().getScope().toString(),simple)).isPresent()).toList();
        boolean references = unit.findAll(MethodReferenceExpr.class).stream().anyMatch(ref ->
            ref.getIdentifier().equals("durability") &&
            (owner(ref.getScope().toString(),simple) || COMMON.stream().anyMatch(k ->
                ref.getScope().toString().equals(MODERN+"."+k) || simple && ref.getScope().toString().equals("ToolMaterial."+k))));
        if (calls.isEmpty() && !references) return List.of();
        require(!references, "Stock durability reference needs target function-type proof");
        require(unit.getPackageDeclaration().map(p -> !p.getNameAsString().matches("net(?:\\..*)?")).orElse(false) &&
            unit.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic() ||
                i.getName().getIdentifier().equals("ToolMaterial") && !i.getNameAsString().equals(MODERN)),
            "Stock durability requires exact native type ownership");
        require(unit.findAll(SimpleName.class).stream().noneMatch(n -> Set.of("net","ToolMaterial").contains(n.asString()) &&
            n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof Parameter ||
                p instanceof TypeDeclaration<?> || p instanceof TypeParameter || p instanceof EnumConstantDeclaration).orElse(false)),
            "Stock durability has a shadowed native owner");
        var lines = new ArrayList<Integer>(); lines.add(0);
        for (int i=0;i<source.length();i++) {
            char c=source.charAt(i);
            if (c=='\n' || c=='\r' && (i+1==source.length() || source.charAt(i+1)!='\n')) lines.add(i+1);
        }
        var out = new ArrayList<NeoBackportItemPredicateOwner.Edit>();
        var projected = new StringBuilder(source);
        for (var call : calls) {
            var field = call.getScope().orElseThrow().asFieldAccessExpr();
            String constant = field.getNameAsString();
            require(call.getArguments().isEmpty() && call.getTypeArguments().isEmpty() && COMMON.contains(constant),
                "No target scalar for this stock ToolMaterial durability shape");
            int[] spans=span(lines,call);
            String current=source.substring(spans[0],spans[1]);
            require(current.equals("ToolMaterial."+constant+".durability()") ||
                current.equals(MODERN+"."+constant+".durability()"), "Stock durability could not preserve exact source lexemes");
            String after=OLD+"."+constant+".getUses()";
            out.add(new NeoBackportItemPredicateOwner.Edit(spans[0],current,after));
        }
        if (simple) {
            // Preserve import while any other possible use remains; this rule never lowers material-valued expressions.
            var omitted = new ArrayList<int[]>();
            omitted.add(span(lines,imports.get(0)));
            for (var c : calls) omitted.add(span(lines,c));
            omitted.sort((a,b) -> Integer.compare(b[0],a[0]));
            for (var p : omitted) projected.delete(p[0],p[1]);
            if (!java.util.regex.Pattern.compile("(?<![\\p{javaJavaIdentifierPart}])ToolMaterial(?![\\p{javaJavaIdentifierPart}])")
                    .matcher(projected).find()) {
                var p=span(lines,imports.get(0));
                String text=source.substring(p[0],p[1]);
                require(text.equals("import "+MODERN+";"), "Cannot remove changed ToolMaterial import lexemes");
                out.add(new NeoBackportItemPredicateOwner.Edit(p[0],text,""));
            }
        }
        return List.copyOf(out);
    }

    private static boolean owner(String name, boolean simple) {
        return name.equals(MODERN) || simple && name.equals("ToolMaterial");
    }

    private static int[] span(List<Integer> starts,Node node) {
        var range=node.getRange().orElseThrow();
        return new int[]{starts.get(range.begin.line-1)+range.begin.column-1,
            starts.get(range.end.line-1)+range.end.column};
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
