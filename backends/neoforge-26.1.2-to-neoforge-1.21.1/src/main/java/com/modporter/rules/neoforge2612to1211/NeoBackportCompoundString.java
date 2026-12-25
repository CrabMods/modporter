package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.*;

/** Preserve the native empty-string default only. Numeric, list and nested-object semantics are unrelated. */
final class NeoBackportCompoundString {
    private static final String NBT="net.minecraft.nbt.CompoundTag";
    private NeoBackportCompoundString() {}
    record Edit(int offset,String before,String after) {}
    private record Bounds(int a,int b) {}

    static List<Edit> edits(String source,CompilationUnit u) {
        return edits(source, u, false);
    }

    static List<Edit> edits(String source,CompilationUnit u,boolean resolved) {
        var calls=u.findAll(MethodCallExpr.class).stream().filter(c->c.getNameAsString().equals("getStringOr")).toList();
        var refs=u.findAll(MethodReferenceExpr.class).stream().filter(c->c.getIdentifier().equals("getStringOr")).toList();
        if(calls.isEmpty() && refs.isEmpty()) return List.of();
        var starts=new ArrayList<Integer>(); starts.add(0);
        for(int i=0;i<source.length();i++) {
            char c=source.charAt(i);
            if(c=='\n' || c=='\r' && (i+1==source.length() || source.charAt(i+1)!='\n')) starts.add(i+1);
        }
        if (resolved) {
            var resolvedOut = new TreeMap<Integer,Edit>();
            for (var c : calls) {
                String owner;
                int paramCount;
                String p0, p1;
                try {
                    var sym = c.resolve();
                    owner = sym.declaringType().getQualifiedName();
                    paramCount = sym.getNumberOfParams();
                    p0 = paramCount == 2 ? sym.getParam(0).getType().describe() : "";
                    p1 = paramCount == 2 ? sym.getParam(1).getType().describe() : "";
                } catch (RuntimeException ex) {
                    owner = c.getScope().map(sc -> {
                        try {
                            var rt = sc.calculateResolvedType();
                            return rt.isReferenceType() ? rt.asReferenceType().getQualifiedName() : null;
                        } catch (RuntimeException ignored) {
                            return null;
                        }
                    }).orElse(null);
                    paramCount = c.getArguments().size();
                    p0 = paramCount == 2 ? safeDescribe(c.getArgument(0)) : "";
                    p1 = paramCount == 2 ? safeDescribe(c.getArgument(1)) : "";
                }
                if ("net.minecraft.nbt.ListTag".equals(owner)) continue; // Handled by NeoBackportListTag
                if (owner != null && !NBT.equals(owner)) continue;
                require(NBT.equals(owner), "CompoundTag receiver could not be resolved");
                require(refs.isEmpty(),"Native CompoundTag reference requires original function type");
                require(paramCount == 2 && "java.lang.String".equals(p0) && "java.lang.String".equals(p1) &&
                    c.getTypeArguments().isEmpty() && c.getArguments().size()==2 && c.getArgument(1).isStringLiteralExpr() &&
                    c.getArgument(1).asStringLiteralExpr().asString().isEmpty(), "Only the exact native empty default is equivalent");
                var name=bounds(starts,c.getName());
                var first=bounds(starts,c.getArgument(0));
                var second=bounds(starts,c.getArgument(1));
                String trailer=source.substring(first.b,second.b);
                require(source.substring(name.a,name.b).equals("getStringOr") &&
                    trailer.replaceAll("\\s+","").equals(",\"\""),"Cannot discard CompoundTag lexemes or comments");
                resolvedOut.put(name.a,new Edit(name.a,"getStringOr","getString"));
                var remaining=trailer.replace(",","").replace("\"\"","");
                resolvedOut.put(first.b,new Edit(first.b,trailer,remaining.isBlank() && !remaining.contains("\n") &&
                    !remaining.contains("\r") ? "" : remaining));
            }
            return List.copyOf(resolvedOut.values());
        }
        boolean imported=u.getImports().stream().anyMatch(i->!i.isAsterisk() && !i.isStatic() && i.getNameAsString().equals(NBT));
        boolean qualified=u.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType.class).stream()
            .anyMatch(t->t.getNameWithScope().equals(NBT));
        if (!imported && !qualified) {
            require(u.getImports().stream().noneMatch(i->i.isAsterisk() && i.getNameAsString().equals("net.minecraft.nbt")),
                "Wildcard NBT owner is not exact");
            return List.of();
        }
        require(refs.isEmpty(),"Native CompoundTag reference requires original function type");
        require(u.getImports().stream().noneMatch(i->i.isAsterisk() || i.isStatic() ||
            Set.of("net","CompoundTag").contains(i.getName().getIdentifier()) && !i.getNameAsString().equals(NBT)),
            "Ambiguous native CompoundTag source import");
        require(u.getPackageDeclaration().map(p -> !Set.of("net","net.minecraft").contains(p.getNameAsString()) &&
            !p.getNameAsString().startsWith("net.minecraft.")).orElse(true),"Native CompoundTag package shadow");
        require(u.findAll(SimpleName.class).stream().noneMatch(n->Set.of("net","CompoundTag").contains(n.asString()) &&
            n.getParentNode().map(p->p instanceof VariableDeclarator || p instanceof Parameter ||
                p instanceof TypeDeclaration<?> || p instanceof TypeParameter || p instanceof EnumConstantDeclaration).orElse(false)),
            "Native CompoundTag name is shadowed");
        var listImported=u.getImports().stream().anyMatch(i->!i.isAsterisk() && !i.isStatic() && i.getNameAsString().equals("net.minecraft.nbt.ListTag"));
        var out=new TreeMap<Integer,Edit>();
        for(var c:calls) {
            // Skip ListTag receivers — owned by NeoBackportListTag
            var scopeName=c.getScope().filter(com.github.javaparser.ast.expr.Expression::isNameExpr).map(x->x.asNameExpr().getNameAsString()).orElse(null);
            if(scopeName!=null && (listImported || u.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType.class).stream().anyMatch(t->t.getNameWithScope().equals("net.minecraft.nbt.ListTag")))) {
                var ownerCall=ancestor(c,CallableDeclaration.class);
                if(ownerCall!=null) {
                    boolean isListLocal=ownerCall.findAll(VariableDeclarator.class).stream().anyMatch(v->v.getNameAsString().equals(scopeName) && v.getType().isClassOrInterfaceType() && (v.getType().asClassOrInterfaceType().getNameWithScope().equals("net.minecraft.nbt.ListTag") || listImported && v.getType().asClassOrInterfaceType().getNameWithScope().equals("ListTag")));
                    boolean isListParam=ownerCall.findAll(Parameter.class).stream().anyMatch(p->p.getNameAsString().equals(scopeName) && p.getType().isClassOrInterfaceType() && (p.getType().asClassOrInterfaceType().getNameWithScope().equals("net.minecraft.nbt.ListTag") || listImported && p.getType().asClassOrInterfaceType().getNameWithScope().equals("ListTag")));
                    if(isListLocal || isListParam) continue;
                }
            }
            require(c.getTypeArguments().isEmpty() && c.getArguments().size()==2 && c.getArgument(1).isStringLiteralExpr() &&
                c.getArgument(1).asStringLiteralExpr().asString().isEmpty(), "Only the exact native empty default is equivalent");
            var receiver=c.getScope().filter(com.github.javaparser.ast.expr.Expression::isNameExpr)
                .map(x->x.asNameExpr().getNameAsString()).orElseThrow(()->new IllegalArgumentException("Undeclared CompoundTag receiver"));
            var method=ancestor(c,CallableDeclaration.class);
            require(method!=null,"No bounded CompoundTag callable owner");
            for(Node at=c;at!=method;at=at.getParentNode().orElseThrow())
                require(!(at instanceof LambdaExpr) && !(at instanceof TypeDeclaration<?>) &&
                    !(at instanceof ObjectCreationExpr x && x.getAnonymousClassBody().isPresent()),
                    "Deferred CompoundTag receiver needs independent ownership");
            var candidates=method.findAll(Parameter.class).stream()
                .filter(p->p.getNameAsString().equals(receiver)).toList();
            require(candidates.size()==1 && candidates.get(0).getParentNode().orElse(null)==method &&
                method.findAll(VariableDeclarator.class).stream().noneMatch(v->v.getNameAsString().equals(receiver)),
                "CompoundTag receiver must be a unique ordinary method/constructor parameter");
            var type=candidates.get(0).getType();
            String spelling=type.isClassOrInterfaceType()?type.asClassOrInterfaceType().getNameWithScope():"";
            require(!candidates.get(0).isVarArgs() && type.isClassOrInterfaceType() &&
                type.asClassOrInterfaceType().getTypeArguments().isEmpty() &&
                (spelling.equals(NBT) || imported && spelling.equals("CompoundTag")),
                "CompoundTag receiver does not declare the native versioned type");
            var name=bounds(starts,c.getName());
            var first=bounds(starts,c.getArgument(0));
            var second=bounds(starts,c.getArgument(1));
            String trailer=source.substring(first.b,second.b);
            require(source.substring(name.a,name.b).equals("getStringOr") &&
                trailer.replaceAll("\\s+","").equals(",\"\""),"Cannot discard CompoundTag lexemes or comments");
            out.put(name.a,new Edit(name.a,"getStringOr","getString"));
            var remaining=trailer.replace(",","").replace("\"\"","");
            out.put(first.b,new Edit(first.b,trailer,remaining.isBlank() && !remaining.contains("\n") &&
                !remaining.contains("\r") ? "" : remaining));
        }
        return List.copyOf(out.values());
    }

    private static Bounds bounds(List<Integer> starts,Node n) {
        var range=n.getRange().orElseThrow();
        return new Bounds(starts.get(range.begin.line-1)+range.begin.column-1,starts.get(range.end.line-1)+range.end.column);
    }
    private static <T extends Node> T ancestor(Node n,Class<T> type) {
        for(var p=n.getParentNode();p.isPresent();p=p.get().getParentNode())
            if(type.isInstance(p.get())) return type.cast(p.get());
        return null;
    }
    private static String safeDescribe(com.github.javaparser.ast.expr.Expression expr) {
        try { return expr.calculateResolvedType().describe(); } catch (RuntimeException ex) { return ""; }
    }
    private static void require(boolean ok,String message) { if(!ok) throw new IllegalArgumentException(message); }
}
