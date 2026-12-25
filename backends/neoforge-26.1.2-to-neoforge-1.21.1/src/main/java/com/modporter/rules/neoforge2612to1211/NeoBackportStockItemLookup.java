package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.*;

/** The explicit BuiltInRegistries.ITEM parse overload has the same native fallback and alias behavior. */
final class NeoBackportStockItemLookup {
    private static final String REG = "net.minecraft.core.registries.BuiltInRegistries";
    private static final String ID = "net.minecraft.resources.Identifier";

    private NeoBackportStockItemLookup() {}

    record Edit(int offset, String before, String after) {}

    static List<Edit> edits(String source, CompilationUnit unit) {
        return edits(source, unit, false);
    }

    static List<Edit> edits(String source, CompilationUnit unit, boolean resolved) {
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (int n=0;n<source.length();n++) {
            char c=source.charAt(n);
            if (c=='\n' || c=='\r' && (n+1==source.length() || source.charAt(n+1)!='\n')) starts.add(n+1);
        }
        var result = new TreeMap<Integer,Edit>();
        var methods = unit.findAll(MethodCallExpr.class);
        if (resolved) {
            boolean allResolved = true;
            for (var node : unit.findAll(MethodReferenceExpr.class)) {
                if (node.getIdentifier().equals("getValue") && (nativeItem(unit,node.getScope()) ||
                    node.getScope().toString().equals(REG+".ITEM") ||
                    node.getScope().toString().equals("BuiltInRegistries.ITEM") &&
                        unit.getImports().stream().anyMatch(i->!i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(REG)))) {
                    throw new IllegalArgumentException("Native ITEM lookup method references need target function-type evidence");
                }
            }
            for (var call : methods) {
                if (!call.getNameAsString().equals("getValue") || call.getArguments().size() != 1 || !call.getTypeArguments().isEmpty()) {
                    continue;
                }
                try {
                    var sym = call.resolve();
                    var decl = sym.declaringType();
                    boolean isRegistry = isRegistryType(decl);
                    if (!isRegistry) continue;
                    String p0 = sym.getNumberOfParams() == 1 ? sym.getParam(0).getType().describe() : "";
                    if (!ID.equals(p0)) continue;
                    var pos = call.getName().getBegin().orElseThrow();
                    int start = starts.get(pos.line-1)+pos.column-1;
                    require(source.startsWith("getValue", start), "Native ITEM lookup token drift");
                    result.put(start, new Edit(start, "getValue", "get"));
                } catch (RuntimeException ex) {
                    if (call.getScope().map(x -> nativeItem(unit, x)).orElse(false)) {
                        allResolved = false;
                        break;
                    }
                }
            }
            if (allResolved) return List.copyOf(result.values());
            result.clear();
        }
        require(unit.getImports().stream().noneMatch(i ->
            i.isStatic() && (i.getNameAsString().equals(REG+".ITEM") || i.isAsterisk() && i.getNameAsString().equals(REG))),
            "Static Native ITEM lookup needs its own resolved owner evidence");
        for (var node : unit.findAll(MethodReferenceExpr.class)) {
            if (node.getIdentifier().equals("getValue") && (nativeItem(unit,node.getScope()) ||
                node.getScope().toString().equals(REG+".ITEM") ||
                node.getScope().toString().equals("BuiltInRegistries.ITEM") &&
                    unit.getImports().stream().anyMatch(i->!i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(REG)))) {
                throw new IllegalArgumentException("Native ITEM lookup method references need target function-type evidence");
            }
        }
        for (var call : methods) {
            if (!call.getNameAsString().equals("getValue") || !call.getScope().map(x->nativeItem(unit,x)).orElse(false))
                continue;
            require(call.getTypeArguments().isEmpty() && call.getArguments().size()==1 &&
                call.getArgument(0).isMethodCallExpr(), "Native ITEM lookup needs a bound identifier carrier");
            var id = call.getArgument(0).asMethodCallExpr();
            require(id.getNameAsString().equals("parse") && id.getTypeArguments().isEmpty() &&
                id.getArguments().size()==1 && id.getScope().map(x->canon(unit,x,"Identifier",ID)).orElse(false),
                "Native ITEM lookup parse is not a bound vanilla identifier");
            require(unit.getPackageDeclaration().map(p -> !p.getNameAsString().equals("net") &&
                !p.getNameAsString().startsWith("net.minecraft.")).orElse(true),
                "Native ITEM lookup package can shadow native types");
            require(unit.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic() ||
                Set.of("net","BuiltInRegistries","Identifier").contains(i.getName().getIdentifier()) &&
                !Set.of(REG,ID).contains(i.getNameAsString())), "Native ITEM lookup has ambiguous imports");
            require(unit.findAll(SimpleName.class).stream().noneMatch(n ->
                Set.of("net","BuiltInRegistries","Identifier").contains(n.asString()) && n.getParentNode().map(p ->
                   p instanceof VariableDeclarator || p instanceof Parameter ||
                   p instanceof TypeDeclaration<?> || p instanceof TypeParameter ||
                   p instanceof EnumConstantDeclaration).orElse(false)), "Native ITEM lookup owner is shadowed");
            var pos = call.getName().getBegin().orElseThrow();
            int start = starts.get(pos.line-1)+pos.column-1;
            require(source.startsWith("getValue",start),"Native ITEM lookup token drift");
            result.put(start,new Edit(start,"getValue","get"));
        }
        return List.copyOf(result.values());
    }

    private static boolean isRegistryType(com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration decl) {
        if ("net.minecraft.core.Registry".equals(decl.getQualifiedName())) return true;
        try {
            return decl.getAllAncestors().stream().anyMatch(a -> "net.minecraft.core.Registry".equals(a.getQualifiedName()));
        } catch (RuntimeException ex) {
            return Set.of("net.minecraft.core.DefaultedRegistry", "net.minecraft.core.MappedRegistry", "net.minecraft.core.WritableRegistry")
                .contains(decl.getQualifiedName());
        }
    }

    private static boolean nativeItem(CompilationUnit u, Expression x) {
        return x.isFieldAccessExpr() && x.asFieldAccessExpr().getNameAsString().equals("ITEM") &&
            canon(u,x.asFieldAccessExpr().getScope(),"BuiltInRegistries",REG);
    }

    private static boolean canon(CompilationUnit u, Expression x, String shortName, String fqName) {
        String spelling=x.toString();
        return spelling.equals(fqName) || spelling.equals(shortName) &&
            u.getImports().stream().anyMatch(i->!i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(fqName));
    }

    private static void require(boolean ok, String message) {
        if(!ok) throw new IllegalArgumentException(message);
    }
}
