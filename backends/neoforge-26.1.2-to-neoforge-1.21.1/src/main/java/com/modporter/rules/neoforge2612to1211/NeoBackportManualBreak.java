package com.modporter.rules.neoforge2612to1211;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.TypeParameter;
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit;
import java.nio.file.Path;
import java.util.*;

/**
 * The native block-break event moved. This inverse is ONLY for a manually
 * constructed, immediately posted event that gates a direct removal. Both
 * loaders take (Level, BlockPos, BlockState, Player), and use bus 8.0.5's
 * ICancellableEvent state. The public CommonHooks.fireBlockBreak wrappers
 * do NOT agree: in .126 the notification also requires shouldNotifyClient,
 * whereas .230 sends the correction on cancellation. Neither wrapper is
 * used on this path. Never insert one, synthesize a packet or migrate an
 * externally used event type as though it were a local variable.
 */
final class NeoBackportManualBreak {
    static final String SOURCE = "net.neoforged.neoforge.event.level.block.BreakBlockEvent";
    static final String TARGET = "net.neoforged.neoforge.event.level.BlockEvent.BreakEvent";
    static final String SECTION = "backport-manual-break";
    static final String POLICY = "Move only the native event type in a manual block removal. " +
        "Keep one post, cancellation before removal, flags and the original return value. " +
        "No CommonHooks injection or notification packet. Requires stock bus and native bindings; " +
        "external listener behavior and live block updates remain unverified.";

    private static final String NEO = "net.neoforged.neoforge.common.NeoForge";
    private static final String BLOCK = "net.neoforged.neoforge.event.level.BlockEvent";
    private static final Map<String,String> STOCK = Map.of(
        "Level", "net.minecraft.world.level.Level", "BlockPos", "net.minecraft.core.BlockPos",
        "BlockState", "net.minecraft.world.level.block.state.BlockState",
        "Player", "net.minecraft.world.entity.player.Player", "NeoForge", NEO);
    private static final Set<String> RESERVED = Set.of("net","NeoForge","Level","BlockPos","BlockState","Player",
        "BreakEvent","BreakBlockEvent","BlockEvent");
    private static final Set<String> NOTIFY = Set.of("shouldNotifyClient","setNotifyClient","fireBlockBreak");
    private static final Set<String> ALIASES = Set.of("Event","ICancellableEvent","BreakEvent");

    private static final Set<String> REFLECTIVE=Set.of("getMethods","getDeclaredMethods","forName","loadClass",
        "findVirtual","findSpecial","findStatic","unreflect","fromMethodDescriptorString");

    private NeoBackportManualBreak() {}

    static boolean candidate(CompilationUnit unit) {
        return unit.findAll(ObjectCreationExpr.class).stream().anyMatch(c -> c.getType().getNameWithScope().equals(SOURCE));
    }

    static List<Edit> edits(Path root, Path file, String text, List<Integer> starts,
                            Map<Path,CompilationUnit> project) {
        NeoBackportModelLight.requireModelSources(root,project);
        var unit=project.get(file);
        require(unit!=null && unit.getTokenRange().orElseThrow().toString().equals(text),"source changed during planning");
        projectOwnership(project,unit);
        var result=new ArrayList<Edit>();
        var covered=Collections.newSetFromMap(new IdentityHashMap<Node,Boolean>());
        for (var creation:unit.findAll(ObjectCreationExpr.class)) {
            if (!creation.getType().getNameWithScope().equals(SOURCE)) continue;
            var declaration=local(creation);
            var method=validateUse(creation,declaration);
            require(method.getParentNode().orElseThrow()==unit.getType(0),"nested dispatch owner");
            for (var t:List.of(creation.getType(),declaration.getType().asClassOrInterfaceType())) {
                require(t.getNameWithScope().equals(SOURCE) && t.toString().equals(SOURCE) && covered.add(t.getName()),
                    "not a plain fully qualified break type");
                var position=t.getBegin().orElseThrow();
                int offset=starts.get(position.line-1)+position.column-1;
                require(text.startsWith(SOURCE,offset) && t.getTokenRange().orElseThrow().toString().equals(SOURCE),
                    "event token drift or comment within the type");
                result.add(new Edit(offset,SOURCE,TARGET));
            }
        }
        require(!result.isEmpty() && unit.findAll(SimpleName.class).stream()
            .filter(n->n.asString().equals("BreakBlockEvent")).allMatch(covered::contains),"extra event consumer");
        return List.copyOf(result);
    }

    private static void projectOwnership(Map<Path,CompilationUnit> project, CompilationUnit unit) {
        var scope=unit.getPackageDeclaration().orElseThrow().getNameAsString();
        var owner=one(unit.getTypes(),"ambiguous source type").asClassOrInterfaceDeclaration();
        require(!owner.isInterface() && owner.getExtendedTypes().isEmpty() &&
            owner.getImplementedTypes().isEmpty() && owner.getTypeParameters().isEmpty() &&
            owner.getAnnotations().isEmpty(),"unknown member or inherited type");
        require(unit.getImports().stream().noneMatch(i->i.isStatic() || i.isAsterisk()),"unbound imports");
        for (var item:STOCK.entrySet()) {
            var bound=unit.getImports().stream().filter(i->i.getName().getIdentifier().equals(item.getKey())).toList();
            require(one(bound,"ambiguous native import: "+item.getKey()).getNameAsString().equals(item.getValue()),
                "foreign binding for "+item.getKey());
        }
        for (var entry:project.values()) {
            var pkg=entry.getPackageDeclaration().orElseThrow().getNameAsString();
            String source=entry.getTokenRange().orElseThrow().toString();
            require(!source.contains("\\u") && source.codePoints().noneMatch(Character::isIdentifierIgnorable) &&
                !pkg.equals("net") && !pkg.equals("net.neoforged") && !pkg.startsWith("net.neoforged.") &&
                !pkg.equals("net.minecraft") && !pkg.startsWith("net.minecraft."),"unowned package or escaped identifier");
            if (pkg.equals(scope)) {
                for (var t:entry.findAll(TypeDeclaration.class))
                    require(!RESERVED.contains(t.getNameAsString()) &&
                        (t==owner || !owner.getNameAsString().equals(t.getNameAsString())),"native or owner shadow");
            }
            for (var imp:entry.getImports()) {
                String name=imp.getNameAsString();
                require(!name.endsWith(".BreakBlockEvent") && !name.endsWith(".BreakEvent") &&
                    (!name.endsWith(".BlockEvent") || name.equals(BLOCK) && !imp.isAsterisk() && !imp.isStatic()) &&
                    !(imp.isAsterisk() && name.startsWith("net.neoforged.neoforge.event.level")),
                    "unreviewed event import or wildcard");
            }
            for (var n:entry.findAll(SimpleName.class)) {
                String name=n.asString();
                require(!ALIASES.contains(name) && !NOTIFY.contains(name) &&
                    (entry==unit || !name.equals("BreakBlockEvent")),"unreviewed event use or notification");
                if (name.equals("BlockEvent")) {
                    var type=n.getParentNode().orElseThrow();
                    require(type instanceof ClassOrInterfaceType &&
                        type.getParentNode().orElse(null) instanceof ClassOrInterfaceType nested &&
                        nested.getScope().orElse(null)==type && !nested.getNameAsString().equals("BreakEvent"),
                        "base event may expose or observe the break event");
                }
            }
            for (var s:entry.findAll(LiteralStringValueExpr.class)) {
                String value=s.getValue();
                require(!value.contains("BreakBlockEvent") && !value.contains("BlockEvent$BreakEvent") &&
                    !value.contains("BlockEvent.BreakEvent") && !value.contains("/event/level/BlockEvent;") &&
                    !NOTIFY.contains(value),"event descriptor or reflective selector");
            }
            for (var ref:entry.findAll(MethodReferenceExpr.class)) {
                String name=ref.getIdentifier();
                require(!REFLECTIVE.contains(name) && !NOTIFY.contains(name) &&
                    !name.equals("getDeclaredMethod") && !name.equals("getMethod"),
                    "unreviewed selector or reflective method reference");
            }
            for (var call:entry.findAll(MethodCallExpr.class)) {
                switch(call.getNameAsString()) {
                    case "getMethod","getDeclaredMethod" -> require(!call.getArguments().isEmpty() &&
                        call.getArgument(0).isStringLiteralExpr() &&
                        !NOTIFY.contains(call.getArgument(0).asStringLiteralExpr().asString()), "dynamic event lookup");
                    default -> require(!REFLECTIVE.contains(call.getNameAsString()),"unchecked reflective use");
                }
            }
        }
        require(unit.findAll(TypeParameter.class).stream().noneMatch(t->RESERVED.contains(t.getNameAsString())) &&
            unit.findAll(Parameter.class).stream().noneMatch(t->RESERVED.contains(t.getNameAsString())) &&
            unit.findAll(TypePatternExpr.class).stream().noneMatch(t->RESERVED.contains(t.getNameAsString())) &&
            unit.findAll(VariableDeclarator.class).stream().noneMatch(t->RESERVED.contains(t.getNameAsString())) &&
            unit.getImports().stream().noneMatch(i->i.getName().getIdentifier().equals("net")),
            "type, member or package shadow");
    }

    private static VariableDeclarator local(ObjectCreationExpr creation) {
        require(creation.getScope().isEmpty() && creation.getAnonymousClassBody().isEmpty() &&
            creation.getTypeArguments().isEmpty() && creation.getArguments().size()==4 &&
            creation.getArguments().stream().allMatch(Expression::isNameExpr),
            "expected native constructor with four direct values");
        require(creation.getParentNode().orElseThrow() instanceof VariableDeclarator &&
            creation.getParentNode().orElseThrow().getParentNode().orElseThrow() instanceof VariableDeclarationExpr,
            "constructor escapes its direct local");
        var variable=(VariableDeclarator)creation.getParentNode().orElseThrow();
        var declaration=(VariableDeclarationExpr)variable.getParentNode().orElseThrow();
        require(one(declaration.getVariables(),"multiple event values")==variable &&
            variable.getInitializer().orElse(null)==creation && declaration.getAnnotations().isEmpty(),
            "event must be initialized locally and directly");
        return variable;
    }

    private static MethodDeclaration validateUse(ObjectCreationExpr creation,VariableDeclarator variable) {
        var occurrence=variable.getParentNode().orElseThrow().getParentNode().orElseThrow();
        require(occurrence instanceof ExpressionStmt && occurrence.getParentNode().orElseThrow() instanceof BlockStmt &&
            occurrence.getParentNode().orElseThrow().getParentNode().orElseThrow() instanceof MethodDeclaration,
            "expected top-level method statements");
        var block=(BlockStmt)occurrence.getParentNode().orElseThrow();
        var method=(MethodDeclaration)block.getParentNode().orElseThrow();
        require(method.getBody().orElseThrow()==block && method.isStatic() &&
            method.getType().asString().equals("boolean") && method.getTypeParameters().isEmpty() &&
            method.getAnnotations().isEmpty() && method.getReceiverParameter().isEmpty(),"unbound or deferred removal");
        var stmts=block.getStatements();
        int k=0;
        while(k<stmts.size() && stmts.get(k)!=occurrence) k++;
        require(k>0 && k+5==stmts.size(),"event and terminal removal must be adjacent");
        String level=creation.getArgument(0).asNameExpr().getNameAsString();
        String pos=creation.getArgument(1).asNameExpr().getNameAsString();
        String state=creation.getArgument(2).asNameExpr().getNameAsString();
        String player=creation.getArgument(3).asNameExpr().getNameAsString();
        String event=variable.getNameAsString();
        Set<String> names=Set.of(level,pos,state,player,event);
        for(var param:Map.of(level,"Level",pos,"BlockPos",player,"Player").entrySet()) {
            var p=one(method.getParameters().stream().filter(a->a.getNameAsString().equals(param.getKey())).toList(),
                "unknown native parameter "+param.getKey());
            require(!p.isVarArgs() && p.getType().asString().equals(param.getValue()),"native parameter type mismatch");
        }
        var value=one(stmts.get(0).asExpressionStmt().getExpression().asVariableDeclarationExpr().getVariables(),
            "expected one current state");
        require(value.getType().asString().equals("BlockState") && value.getNameAsString().equals(state) &&
            value.getInitializer().isPresent(),"unbound block state");
        direct(value.getInitializer().orElseThrow(),level,"getBlockState",pos);
        require(method.findAll(AssignExpr.class).stream().noneMatch(a->a.getTarget().findAll(SimpleName.class)
            .stream().anyMatch(n->names.contains(n.asString()))),"rebound block inputs");
        var post=stmts.get(k+1).asExpressionStmt().getExpression().asMethodCallExpr();
        direct(post,"NeoForge.EVENT_BUS","post",event);
        var veto=stmts.get(k+2).asIfStmt();
        direct(veto.getCondition(),event,"isCanceled");
        require(veto.getElseStmt().isEmpty() && literalReturn(veto.getThenStmt(),false),
            "cancellation must directly prevent removal");
        var remove=stmts.get(k+3).asExpressionStmt().getExpression().asMethodCallExpr();
        require(remove.getArguments().size()==2 && remove.getArgument(1).isBooleanLiteralExpr() &&
            !remove.getArgument(1).asBooleanLiteralExpr().getValue(),"unverified removal flag");
        direct(remove,level,"removeBlock",pos,"false");
        require(literalReturn(stmts.get(k+4),true),"unbound removal result");
        require(method.findAll(SimpleName.class).stream().filter(n->n.asString().equals(event)).count()==3 &&
            method.findAll(MethodCallExpr.class).stream().filter(m->m.getNameAsString().equals("post")).count()==1,
            "event used outside the one cancellation decision");
        return method;
    }

    private static void direct(Expression expr,String scope,String name,String... args) {
        var call=expr.asMethodCallExpr();
        require(call.getScope().orElseThrow().toString().equals(scope) && call.getNameAsString().equals(name) &&
            call.getTypeArguments().isEmpty() && call.getArguments().size()==args.length,
            "expected a direct "+scope+"."+name+" call");
        for(int i=0;i<args.length;i++) require(call.getArgument(i).toString().equals(args[i]),"changed "+name+" argument");
    }

    private static boolean literalReturn(Statement stmt,boolean expected) {
        if (stmt.isBlockStmt()) stmt=one(stmt.asBlockStmt().getStatements(),"additional branch effects");
        return stmt.isReturnStmt() && stmt.asReturnStmt().getExpression().map(e->e.isBooleanLiteralExpr() &&
            e.asBooleanLiteralExpr().getValue()==expected).orElse(false);
    }

    private static <T> T one(Collection<T> items,String reason) {
        require(items.size()==1,reason);
        return items.iterator().next();
    }

    private static void require(boolean ok,String reason) {
        if(!ok) throw new IllegalArgumentException("Manual block break: "+reason);
    }
}
