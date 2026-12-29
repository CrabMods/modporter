package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.*;

final class NeoBackportMainInventoryList {
    private static final String PLAYER="net.minecraft.world.entity.player.Player";
    private static final String INVENTORY="net.minecraft.world.entity.player.Inventory";
    private static final String CALL="getNonEquipmentItems";
    private NeoBackportMainInventoryList() {}

    record Edit(int offset,String before,String after) {}

    static List<Edit> edits(String source,CompilationUnit u) {
        return edits(source, u, false);
    }

    static List<Edit> edits(String source,CompilationUnit u,boolean resolved) {
        var methods=u.findAll(MethodCallExpr.class).stream().filter(m->m.getNameAsString().equals(CALL)).toList();
        var references=u.findAll(MethodReferenceExpr.class).stream().filter(m->m.getIdentifier().equals(CALL)).toList();
        if(methods.isEmpty() && references.isEmpty()) return List.of();
        if (!resolved) {
            if (u.getImports().stream().noneMatch(i -> i.getNameAsString().equals(PLAYER)) &&
                u.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType.class).stream()
                    .noneMatch(t->t.getNameWithScope().equals(PLAYER))) {
                require(u.getImports().stream().noneMatch(i->i.isAsterisk() &&
                    i.getNameAsString().equals("net.minecraft.world.entity.player")), "Unknown main inventory type import");
                return List.of();
            }
            require(references.isEmpty(),"Main inventory method reference requires original function-type evidence");
            require(u.getPackageDeclaration().map(p -> !Set.of("net","net.minecraft").contains(p.getNameAsString()) &&
                !p.getNameAsString().startsWith("net.minecraft.")).orElse(true),"Native Player package shadow");
            require(u.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic() ||
                Set.of("net","Player").contains(i.getName().getIdentifier()) && !i.getNameAsString().equals(PLAYER)),
                "Ambiguous native Player import");
            require(u.findAll(SimpleName.class).stream().noneMatch(n ->
                Set.of("net","Player").contains(n.asString()) && n.getParentNode().map(p ->
                    p instanceof VariableDeclarator || p instanceof Parameter || p instanceof TypeDeclaration<?> ||
                    p instanceof TypeParameter || p instanceof EnumConstantDeclaration).orElse(false)),
                "Native Player type is shadowed");
        }
        var starts=new ArrayList<Integer>(); starts.add(0);
        for (int n=0;n<source.length();n++) {
            char c=source.charAt(n);
            if(c=='\n' || c=='\r' && (n+1==source.length() || source.charAt(n+1)!='\n')) starts.add(n+1);
        }
        var out=new TreeMap<Integer,Edit>();
        for (var call:methods) {
            if (resolved) {
                String owner;
                int paramCount;
                try {
                    var sym = call.resolve();
                    owner = sym.declaringType().getQualifiedName();
                    paramCount = sym.getNumberOfParams();
                } catch (RuntimeException ex) {
                    owner = null;
                    paramCount = -1;
                }
                if (owner == null) {
                    owner = call.getScope().map(sc -> {
                        try {
                            var rt = sc.calculateResolvedType();
                            return rt.isReferenceType() ? rt.asReferenceType().getQualifiedName() : null;
                        } catch (RuntimeException ignored) {
                            return null;
                        }
                    }).orElse(null);
                    if (INVENTORY.equals(owner) && call.getArguments().isEmpty()) {
                        paramCount = 0;
                    }
                }
                if (owner != null && !INVENTORY.equals(owner)) continue;
                require(INVENTORY.equals(owner) && paramCount == 0 && call.getArguments().isEmpty() && call.getTypeArguments().isEmpty(),
                    "Main inventory receiver is not a resolved vanilla Inventory");
                require(references.isEmpty(),"Main inventory method reference requires original function-type evidence");
                var get=call.getScope().filter(Expression::isMethodCallExpr).map(Expression::asMethodCallExpr).orElse(null);
                if (get != null && get.getNameAsString().equals("getInventory") && get.getArguments().isEmpty() && get.getTypeArguments().isEmpty()) {
                    try {
                        var gs = get.resolve();
                        var decl = gs.declaringType();
                        boolean isPlayer = PLAYER.equals(decl.getQualifiedName()) ||
                            decl.getAllAncestors().stream().anyMatch(a -> PLAYER.equals(a.getQualifiedName()));
                        require(isPlayer, "Main inventory receiver is not a resolved vanilla Player");
                    } catch (RuntimeException ex) {
                        throw new IllegalArgumentException("Main inventory receiver is not a resolved vanilla Player", ex);
                    }
                }
            } else {
                require(call.getArguments().isEmpty() && call.getTypeArguments().isEmpty(), "Not the native no-arg main inventory query");
                var get=call.getScope().filter(Expression::isMethodCallExpr).map(Expression::asMethodCallExpr).orElse(null);
                require(get!=null && get.getNameAsString().equals("getInventory") && get.getArguments().isEmpty() &&
                    get.getTypeArguments().isEmpty() && get.getScope().filter(x->player(x,call,u)).isPresent(),
                    "Main inventory receiver is not a lexically bound vanilla Player");
            }
            var p=call.getName().getBegin().orElseThrow(); var q=call.getEnd().orElseThrow();
            int begin=starts.get(p.line-1)+p.column-1, end=starts.get(q.line-1)+q.column;
            var text=source.substring(begin,end);
            require(text.startsWith(CALL) && text.substring(CALL.length()).replaceAll("\\s+","").equals("()"),
                "Main inventory access trivia cannot be dropped");
            // Retain all whitespace/line endings while exchanging the former name and removing only its empty call parentheses.
            int paren=text.indexOf('('), close=text.lastIndexOf(')');
            var replacement="items"+text.substring(CALL.length(),paren)+text.substring(paren+1,close);
            out.put(begin,new Edit(begin,text,replacement));
        }
        return List.copyOf(out.values());
    }

    private static boolean player(Expression x,Node call,CompilationUnit u) {
        var method=nearest(call,MethodDeclaration.class);
        if(method==null) return false;
        var type=method.getParentNode().orElse(null);
        if(!(type instanceof ClassOrInterfaceDeclaration c)) return false;
        for(Node at=call;at!=method;at=at.getParentNode().orElseThrow()) {
            if(at instanceof LambdaExpr || at instanceof TypeDeclaration<?> ||
                at instanceof ObjectCreationExpr o && o.getAnonymousClassBody().isPresent()) return false;
        }
        if (!x.isNameExpr() && !(x.isFieldAccessExpr() && x.asFieldAccessExpr().getScope().isThisExpr() &&
                    x.asFieldAccessExpr().getScope().asThisExpr().getTypeName().isEmpty())) return false;
        var name=x.isNameExpr()?x.asNameExpr().getNameAsString():x.asFieldAccessExpr().getNameAsString();
        var parms=method.findAll(Parameter.class).stream().filter(z->z.getNameAsString().equals(name)).toList();
        boolean local=method.findAll(VariableDeclarator.class).stream().anyMatch(v->v.getNameAsString().equals(name));
        if(x.isNameExpr() && (local || !parms.isEmpty())) {
            return !local && parms.size()==1 && method.getParameters().stream().anyMatch(p->p==parms.get(0)) &&
                !parms.get(0).isVarArgs() && nativeType(u,parms.get(0).getType());
        }
        if(method.isStatic()) return false;
        var fields=c.getFields().stream().filter(f->f.isFinal() && !f.isStatic())
            .flatMap(f->f.getVariables().stream()).filter(v->v.getNameAsString().equals(name)).toList();
        return fields.size()==1 && nativeType(u,fields.get(0).getType());
    }

    private static boolean nativeType(CompilationUnit u,Type t) {
        if(!t.isClassOrInterfaceType()) return false;
        var name=t.asClassOrInterfaceType().getNameWithScope();
        return t.asClassOrInterfaceType().getTypeArguments().isEmpty() &&
            (name.equals(PLAYER) || name.equals("Player") && u.getImports().stream().anyMatch(i ->
                !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(PLAYER)));
    }
    private static <T extends Node> T nearest(Node node,Class<T> type) {
        for(var at=node.getParentNode();at.isPresent();at=at.get().getParentNode())
            if(type.isInstance(at.get())) return type.cast(at.get());
        return null;
    }
    private static void require(boolean ok,String reason) {
        if(!ok) throw new IllegalArgumentException(reason);
    }
}
