package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import java.util.*;

final class NeoBackportDirectionVector {
    private static final String OWNER = "net.minecraft.core.Direction";
    private static final String METHOD = "getUnitVec3i";
    private static final Set<String> AXES = Set.of("UP","DOWN","NORTH","SOUTH","EAST","WEST");
    private NeoBackportDirectionVector() {}

    static List<Edit> edits(String source, CompilationUnit unit) {
        var hasName = unit.findAll(MethodCallExpr.class).stream().anyMatch(c->c.getNameAsString().equals(METHOD)) ||
            unit.findAll(MethodReferenceExpr.class).stream().anyMatch(r->r.getIdentifier().equals(METHOD));
        if (!hasName) return List.of();
        var requires = unit.getImports().stream().anyMatch(i->i.getNameAsString().equals(OWNER)) ||
            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType.class).stream()
                .anyMatch(t->t.getNameWithScope().equals(OWNER)) ||
            unit.findAll(MethodCallExpr.class).stream().anyMatch(c -> c.getNameAsString().equals(METHOD) &&
                c.getScope().map(s->s.toString().contains(OWNER)).orElse(false)) ||
            unit.findAll(MethodReferenceExpr.class).stream().anyMatch(r->r.getIdentifier().equals(METHOD) &&
                r.getScope().toString().contains(OWNER));
        if (!requires) {
            require(unit.getImports().stream().noneMatch(i -> i.isAsterisk() && i.getNameAsString().equals("net.minecraft.core")),
                "Wildcard direction binding has no exact vector owner");
            return List.of();
        }
        require(unit.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic() ||
            Set.of("net","Direction").contains(i.getName().getIdentifier()) && !i.getNameAsString().equals(OWNER)),
            "Ambiguous enum vector import");
        require(unit.getPackageDeclaration().map(p -> !p.getNameAsString().equals("net") &&
            !p.getNameAsString().equals("net.minecraft") && !p.getNameAsString().startsWith("net.minecraft.")).orElse(true), "Direction owner may shadow native types");
        require(!nameShadow(unit,"net") && !nameShadow(unit,"Direction"),"Direction enum namespace is shadowed");
        require(unit.findAll(MethodReferenceExpr.class).stream().noneMatch(r->r.getIdentifier().equals(METHOD)),
            "Direction vector method reference requires target function-type evidence");
        var starts = new ArrayList<Integer>(); starts.add(0);
        for (int n=0;n<source.length();n++) {
            char c=source.charAt(n);
            if (c=='\n' || c=='\r' && (n+1==source.length() || source.charAt(n+1)!='\n')) starts.add(n+1);
        }
        var edits = new TreeMap<Integer,Edit>();
        for (var call : unit.findAll(MethodCallExpr.class)) {
            if (!call.getNameAsString().equals(METHOD)) continue;
            require(call.getTypeArguments().isEmpty() && call.getArguments().isEmpty() &&
                call.getScope().filter(s->directionAt(s,call,unit,0)).isPresent(),
                "No native Direction receiver proof for the vector rename");
            var pos=call.getName().getBegin().orElseThrow();
            int start=starts.get(pos.line-1)+pos.column-1;
            require(source.startsWith(METHOD,start),"Direction vector source token drift");
            edits.put(start,new Edit(start,METHOD,"getNormal"));
        }
        return List.copyOf(edits.values());
    }

    /**
     * 26.1.2 and 1.21.1 have the same DDD narrowing and FFF axis selection. Leave other
     * overloads unclaimed; raw coordinate fields bind the exact primitive descriptor here.
     */
    static List<Edit> nearestEdits(String source, CompilationUnit unit) {
        final String method = "getApproximateNearest";
        final String vector = "net.minecraft.world.phys.Vec3";
        var imports = unit.getImports().stream().filter(i -> !i.isStatic() && !i.isAsterisk()).toList();
        boolean simple = imports.stream().anyMatch(i -> i.getNameAsString().equals(OWNER));
        var calls = unit.findAll(MethodCallExpr.class).stream().filter(c -> c.getNameAsString().equals(method) &&
            c.getScope().map(s -> s.toString().equals(OWNER) || simple && s.toString().equals("Direction")).orElse(false)).toList();
        var refs = unit.findAll(MethodReferenceExpr.class).stream().anyMatch(r -> r.getIdentifier().equals(method) &&
            (r.getScope().toString().equals(OWNER) || simple && r.getScope().toString().equals("Direction")));
        if (calls.isEmpty() && !refs) return List.of();
        require(!refs, "Direction nearest reference requires target function-type evidence");
        require(unit.getPackageDeclaration().map(p -> !p.getNameAsString().matches("net(?:\\..*)?")).orElse(false) &&
            unit.getImports().stream().noneMatch(i -> i.isAsterisk() || i.isStatic() ||
                Set.of("Direction","Vec3").contains(i.getName().getIdentifier()) &&
                !Set.of(OWNER,vector).contains(i.getNameAsString())),
            "Ambiguous Direction nearest owner");
        require(!nameShadow(unit,"net") && !nameShadow(unit,"Direction") && !nameShadow(unit,"Vec3"),
            "Direction nearest owner or vector type is shadowed");

        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (int n=0; n<source.length(); n++) {
            char ch = source.charAt(n);
            if (ch=='\n' || ch=='\r' && (n+1==source.length() || source.charAt(n+1)!='\n')) starts.add(n+1);
        }
        var result = new TreeMap<Integer,Edit>();
        for (var c : calls) {
            var enclosing = nearest(c,MethodDeclaration.class);
            var direct = c.getParentNode().orElse(null);
            require(c.getTypeArguments().isEmpty() && c.getArguments().size()==3 && enclosing!=null &&
                direct instanceof com.github.javaparser.ast.stmt.ReturnStmt &&
                direct.getParentNode().orElse(null)==enclosing.getBody().orElse(null) &&
                enclosing.getParentNode().orElse(null) instanceof TypeDeclaration<?> owner &&
                owner.getParentNode().orElse(null)==unit,
                "Direction nearest requires one direct native DDD return");
            String receiver = null;
            for (int i=0; i<3; i++) {
                final String axis = List.of("x","y","z").get(i);
                var field = c.getArgument(i);
                require(field.isFieldAccessExpr() && field.asFieldAccessExpr().getNameAsString().equals(axis) &&
                    field.asFieldAccessExpr().getScope().isNameExpr(), "Direction nearest needs raw Vec3 x/y/z in source order");
                var name = field.asFieldAccessExpr().getScope().asNameExpr().getNameAsString();
                require(receiver==null || receiver.equals(name), "Direction nearest coordinates are not from the same vector");
                receiver = name;
            }
            final String bound = receiver;
            var params = enclosing.getParameters().stream().filter(p -> p.getNameAsString().equals(bound)).toList();
            require(params.size()==1 && !params.get(0).isVarArgs() &&
                enclosing.findAll(VariableDeclarator.class).stream().noneMatch(v -> v.getNameAsString().equals(bound)) &&
                params.get(0).getType().isClassOrInterfaceType() &&
                params.get(0).getType().asClassOrInterfaceType().getTypeArguments().isEmpty(),
                "Direction nearest coordinates need one native Vec3 parameter");
            var spelling = params.get(0).getType().asClassOrInterfaceType().getNameWithScope();
            require(spelling.equals(vector) || spelling.equals("Vec3") && imports.stream().anyMatch(i ->
                i.getNameAsString().equals(vector)), "Direction nearest coordinates do not belong to native Vec3");
            var pos = c.getName().getBegin().orElseThrow();
            int offset = starts.get(pos.line-1)+pos.column-1;
            require(source.startsWith(method,offset), "Direction nearest source token drift");
            result.put(offset,new Edit(offset,method,"getNearest"));
        }
        return List.copyOf(result.values());
    }

    record Edit(int offset,String before,String after) {}

    private static boolean directionAt(Expression x, Node call, CompilationUnit u,int depth) {
        if (depth>4) return false;
        if (x.isFieldAccessExpr()) {
            var f=x.asFieldAccessExpr();
            return AXES.contains(f.getNameAsString()) && isTypeName(f.getScope().toString(),u);
        }
        if (x.isMethodCallExpr()) {
            var adjacent=x.asMethodCallExpr();
            return adjacent.getNameAsString().equals("getOpposite") && adjacent.getTypeArguments().isEmpty() &&
                adjacent.getArguments().isEmpty() && adjacent.getScope().filter(s->directionAt(s,call,u,depth+1)).isPresent();
        }
        if (!x.isNameExpr()) return false;
        String name=x.asNameExpr().getNameAsString();
        var method=nearest(call,MethodDeclaration.class);
        if (method==null || nearest(call,com.github.javaparser.ast.expr.LambdaExpr.class)!=null) return false;
        var owner=nearest(method,TypeDeclaration.class);
        if (owner==null || method.getParentNode().orElse(null)!=owner ||
            nearest(call,TypeDeclaration.class)!=owner) return false;
        for (Node a=call; a!=method; a=a.getParentNode().orElseThrow()) {
            if (a instanceof com.github.javaparser.ast.expr.ObjectCreationExpr obj &&
                obj.getAnonymousClassBody().isPresent()) return false;
        }
        var param=method.findAll(Parameter.class).stream().filter(p->p.getNameAsString().equals(name)).toList();
        var vars=method.findAll(VariableDeclarator.class).stream().filter(v->v.getNameAsString().equals(name)).toList();
        if (param.size()+vars.size()!=1) return false;
        if (!param.isEmpty())
            return method.getParameters().stream().anyMatch(p->p==param.get(0)) && isDirectionType(param.get(0).getType(),u) &&
                !param.get(0).isVarArgs();
        var v=vars.get(0);
        var declaration=v.getParentNode().orElse(null);
        if (!(declaration instanceof com.github.javaparser.ast.expr.VariableDeclarationExpr) ||
            !(declaration.getParentNode().orElse(null) instanceof com.github.javaparser.ast.stmt.ExpressionStmt statement) ||
            !(statement.getParentNode().orElse(null) instanceof BlockStmt block)) return false;
        return isDirectionType(v.getType(),u) && v.getInitializer().isPresent() &&
            containsBlock(call,block) &&
            v.getBegin().orElseThrow().isBefore(call.getBegin().orElseThrow());
    }
    private static <T extends Node> T nearest(Node child,Class<T> type) {
        for (var at=child.getParentNode();at.isPresent();at=at.get().getParentNode())
            if (type.isInstance(at.get())) return type.cast(at.get());
        return null;
    }

    private static boolean containsBlock(Node call,BlockStmt target) {
        for (var at=Optional.of(call);at.isPresent();at=at.get().getParentNode())
            if (at.get()==target) return true;
        return false;
    }

    private static boolean isDirectionType(Type t,CompilationUnit u) {
        return t.isClassOrInterfaceType() && isTypeName(t.asClassOrInterfaceType().getNameWithScope(),u) &&
            t.asClassOrInterfaceType().getTypeArguments().isEmpty();
    }
    private static boolean isTypeName(String name,CompilationUnit u) {
        return name.equals(OWNER) || name.equals("Direction") && u.getImports().stream().anyMatch(i->
            !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(OWNER));
    }
    private static boolean nameShadow(CompilationUnit u,String query) {
        return u.findAll(SimpleName.class).stream().anyMatch(n-> n.asString().equals(query) &&
            n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof Parameter ||
                p instanceof TypeDeclaration<?> || p instanceof EnumConstantDeclaration || p instanceof TypeParameter).orElse(false));
    }
    private static void require(boolean ok,String message) {
        if(!ok) throw new IllegalArgumentException(message);
    }
}
