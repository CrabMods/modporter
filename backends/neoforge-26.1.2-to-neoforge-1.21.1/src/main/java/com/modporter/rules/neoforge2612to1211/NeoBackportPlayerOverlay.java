package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.expr.TypePatternExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit;
import java.util.*;

/**
 * The overlay half of Neo2612PlayerContracts, in reverse. Keep native virtual
 * Player dispatch: LocalPlayer delivers overlay=true to ChatListener,
 * ServerPlayer forwards to sendSystemMessage(message,true), FakePlayer no-ops.
 * Preserve the target client policy, NOT an unconditional GUI write: in
 * 1.21.1 ChatListener's hideMatchedNames check precedes the cancellable NeoForge
 * System overlay event. 26.1.2 handleOverlay lacks that old privacy gate.
 */
final class NeoBackportPlayerOverlay {
    static final String SECTION = "backport-player-overlay";
    static final String POLICY = "Use native Player.displayClientMessage(component, true) for the action bar. " +
        "Keep virtual dispatch and the cancellable System overlay hook. 1.21.1 may suppress a matched blocked " +
        "name before the hook when hideMatchedNames is enabled; do not bypass that client setting.";
    private static final String PLAYER = "net.minecraft.world.entity.player.Player";
    private static final String LOCAL = "net.minecraft.client.player.LocalPlayer";
    private static final String CONTEXT = "net.minecraft.world.item.context.UseOnContext";
    private static final String CALL = "sendOverlayMessage";
    private static final String TARGET = "displayClientMessage";
    private static final Set<String> NAMES = Set.of("net", "Player", "LocalPlayer", "UseOnContext");
    private static final Set<String> STOCK = Set.of("net.minecraft.world.item.Item", "net.minecraft.world.item.BlockItem",
        "net.minecraft.world.level.block.Block", "net.minecraft.world.level.block.BaseEntityBlock", "java.lang.Object");

    private NeoBackportPlayerOverlay() {}

    static boolean candidate(CompilationUnit u) {
        return (u.getImports().stream().anyMatch(i -> i.getNameAsString().equals(PLAYER) ||
            i.getNameAsString().equals(LOCAL) || i.isAsterisk() && (PLAYER.startsWith(i.getNameAsString()+".") ||
            LOCAL.startsWith(i.getNameAsString()+"."))) ||
            u.findAll(ClassOrInterfaceType.class).stream().anyMatch(t -> Set.of(PLAYER,LOCAL).contains(t.getNameWithScope()))) &&
            (u.findAll(MethodCallExpr.class).stream().anyMatch(m -> m.getNameAsString().equals(CALL)) ||
                u.findAll(MethodReferenceExpr.class).stream().anyMatch(m -> m.getIdentifier().equals(CALL)));
    }

    static List<Edit> edits(String source, CompilationUnit unit, List<Integer> starts, Collection<CompilationUnit> project) {
        require(!source.contains("\\u") && unit.getImports().stream().noneMatch(i -> i.isStatic() || i.isAsterisk() ||
            NAMES.contains(i.getName().getIdentifier()) && !Set.of(PLAYER,LOCAL,CONTEXT).contains(i.getNameAsString())),
            "explicit unshadowed Player imports required");
        require(unit.findAll(MethodReferenceExpr.class).stream().noneMatch(r -> r.getIdentifier().equals(CALL)),
            "method references need a separate function adapter");
        require(unit.findAll(SimpleName.class).stream().noneMatch(n -> NAMES.contains(n.getIdentifier()) &&
            n.getParentNode().map(p -> p instanceof VariableDeclarator || p instanceof TypeDeclaration<?> ||
                p instanceof Parameter || p instanceof TypeParameter || p instanceof TypePatternExpr ||
                p instanceof EnumConstantDeclaration).orElse(false)), "native type shadow");
        String pkg = unit.getPackageDeclaration().orElseThrow().getNameAsString();
        Map<String,ClassOrInterfaceDeclaration> local = new HashMap<>();
        for (var u : project) {
            String owner = u.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
            require(!owner.equals("net") && !owner.equals("net.minecraft") && !owner.startsWith("net.minecraft.") &&
                (!pkg.equals(owner) || u.getTypes().stream().noneMatch(t -> NAMES.contains(t.getNameAsString()))),
                "native package or import shadow");
            // Project player subclasses, mixin callbacks or bridges with either
            // selector require their own override/ABI policy.
            require(u.findAll(MethodDeclaration.class).stream().noneMatch(m -> m.getNameAsString().equals(CALL) ||
                m.getNameAsString().equals(TARGET)), "project-defined dispatch member");
            require(u.findAll(AnnotationExpr.class).stream().noneMatch(a ->
                a.toString().contains(CALL) || a.toString().contains(TARGET)), "message-targeted annotation or injector");
            for (var type : u.getTypes()) if (type instanceof ClassOrInterfaceDeclaration c)
                require(local.put(owner + "." + c.getNameAsString(), c) == null, "multiple type owners");
        }
        var edits = new ArrayList<Edit>();
        for (var call : unit.findAll(MethodCallExpr.class)) {
            if (!call.getNameAsString().equals(CALL)) continue;
            require(call.getParentNode().orElse(null) instanceof ExpressionStmt && call.getArguments().size() == 1 &&
                call.getTypeArguments().isEmpty() && call.getScope().orElse(null) instanceof NameExpr,
                "need a direct single-component native message statement");
            String key = call.getScope().orElseThrow().asNameExpr().getNameAsString();
            Node current = call;
            while (!(current instanceof MethodDeclaration)) {
                require(!(current instanceof TypeDeclaration<?> || current instanceof LambdaExpr ||
                    current instanceof ObjectCreationExpr), "deferred message scope");
                current = current.getParentNode().orElseThrow();
            }
            MethodDeclaration method = (MethodDeclaration) current;
            require(method.getParentNode().orElse(null) instanceof ClassOrInterfaceDeclaration owner &&
                owner.isTopLevelType() && knownAncestors(owner, local, new HashSet<>()),
                "unbound inherited member types");
            require(ownedPlayer(method, key, unit, call), "receiver is not one native Player binding");
            var point = call.getName().getBegin().orElseThrow();
            var end = call.getEnd().orElseThrow();
            int start = starts.get(point.line-1) + point.column-1;
            int close = starts.get(end.line-1) + end.column-1;
            require(source.startsWith(CALL,start) && close > start+CALL.length() && source.charAt(close)==')',
                "native call token drift");
            edits.add(new Edit(start, CALL, TARGET));
            edits.add(new Edit(close, ")", ", true)"));
        }
        return List.copyOf(edits);
    }

    private static boolean ownedPlayer(MethodDeclaration method, String key, CompilationUnit u, Node site) {
        if (method.findAll(TypePatternExpr.class).stream().anyMatch(v -> v.getNameAsString().equals(key))) return false;
        var params = method.findAll(Parameter.class).stream().filter(p -> p.getNameAsString().equals(key)).toList();
        var vars = method.findAll(VariableDeclarator.class).stream().filter(v -> v.getNameAsString().equals(key)).toList();
        if (params.size()==1 && vars.isEmpty()) {
            var p = params.get(0);
            return p.getParentNode().orElse(null)==method && !p.isVarArgs() && player(u,p.getType());
        }
        if (!params.isEmpty() || vars.size()!=1) return false;
        var variable = vars.get(0);
        if (!player(u,variable.getType()) || !(variable.getInitializer().orElse(null) instanceof MethodCallExpr get) ||
            !get.getNameAsString().equals("getPlayer") || get.getTypeArguments().isPresent() || !get.getArguments().isEmpty() ||
            !(get.getScope().orElse(null) instanceof NameExpr ctx)) return false;
        if (method.getParameters().stream().filter(p -> p.getNameAsString().equals(ctx.getNameAsString()) &&
                !p.isVarArgs() && bound(u,p.getType(),CONTEXT)).count()!=1) return false;
        Node line = variable.getParentNode().flatMap(Node::getParentNode).orElseThrow();
        if (!(line instanceof ExpressionStmt) || !(line.getParentNode().orElse(null) instanceof BlockStmt block)) return false;
        for (Node at = site; at!=method; at=at.getParentNode().orElseThrow()) {
            if (at.getParentNode().orElse(null)==block) return line.getBegin().orElseThrow().isBefore(at.getBegin().orElseThrow());
        }
        return false;
    }

    private static boolean player(CompilationUnit u, Type type) {
        return bound(u,type,PLAYER) || bound(u,type,LOCAL);
    }

    private static boolean bound(CompilationUnit u, Type type, String fqcn) {
        if (!type.isClassOrInterfaceType() || type.asClassOrInterfaceType().getTypeArguments().isPresent()) return false;
        String spelling = type.asClassOrInterfaceType().getNameWithScope();
        return spelling.equals(fqcn) || spelling.equals(fqcn.substring(fqcn.lastIndexOf('.')+1)) &&
            u.getImports().stream().anyMatch(i -> i.getNameAsString().equals(fqcn) && !i.isStatic() && !i.isAsterisk());
    }

    // A simple import alone cannot defeat an inherited Player member type.
    // Resolve the project super-chain or leave foreign owners to a typed pass.
    private static boolean knownAncestors(ClassOrInterfaceDeclaration type, Map<String,ClassOrInterfaceDeclaration> local,
                                          Set<String> seen) {
        if (seen.size() >= 64 || !seen.add(type.getFullyQualifiedName().orElseThrow())) return false;
        if (type.getMembers().stream().anyMatch(m -> m instanceof TypeDeclaration<?> nested &&
            NAMES.contains(nested.getNameAsString()))) return false;
        CompilationUnit u = type.findCompilationUnit().orElseThrow();
        var parents = new ArrayList<>(type.getExtendedTypes());
        parents.addAll(type.getImplementedTypes());
        for (var ref : parents) {
            String full = ref.getNameWithScope();
            if (!full.contains(".")) {
                String key = full;
                var imports = u.getImports().stream().filter(i -> !i.isStatic() && !i.isAsterisk() &&
                    i.getName().getIdentifier().equals(key)).toList();
                if (imports.size() > 1) return false;
                full = imports.isEmpty() ? u.getPackageDeclaration().orElseThrow().getNameAsString()+"."+key :
                    imports.get(0).getNameAsString();
            }
            if (STOCK.contains(full)) continue;
            var parent = local.get(full);
            if (parent == null || !knownAncestors(parent, local, seen)) return false;
        }
        return true;
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException("Native Player overlay: "+reason);
    }
}
