package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;

import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * A single physical-client consumer of a source-owned highlight predicate.
 * Proves processing of an already delivered event, never the renderer or registration.
 */
final class HighlightDispatchAttribution {
    private static final String ENTITY = "net.minecraft.entity.Entity";
    private static final String PLAYER = "net.minecraft.entity.player.PlayerEntity";
    private static final String WORLD = "net.minecraft.world.World";
    private static final String BLOCK = "net.minecraft.block.Block";
    private static final String POS = "net.minecraft.util.math.BlockPos";
    private static final String RAY = "net.minecraft.util.math.RayTraceResult";
    private static final String HIT = "net.minecraft.util.math.BlockRayTraceResult";
    private static final String INFO = "net.minecraft.client.renderer.ActiveRenderInfo";
    private static final String NEW_EVENT = "net.minecraftforge.client.event.DrawHighlightEvent";
    private static final String NEW_BUS = "net.minecraftforge.eventbus.api.";
    private static final String VIEW = "modporterHighlightView";

    private final Unit unit;
    private final boolean old;
    private final String event, bus;
    private final Set<Path> selected;
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> proof = new ArrayList<>();

    HighlightDispatchAttribution(Unit unit, boolean old, Set<Path> selected) {
        this.unit = unit;
        this.old = old;
        this.selected = selected;
        event = old ? "net.minecraftforge.client.event.DrawBlockHighlightEvent" : NEW_EVENT;
        bus = old ? "net.minecraftforge.fml.common.eventhandler." : NEW_BUS;
    }

    /**
     * Other source units remain in the dedicated compilation. A local implementation
     * may call another source member, but must not hide registration or dynamic class
     * discovery behind an arbitrary external call. The shared owner scan separately
     * rejects direct references to a selected listener or predicate.
     */
    static void verifyCompanion(Unit source, Set<Path> selected) {
        if (selected.contains(Path.of(source.declarations().getSourceFile().toUri()))) return;
        new com.sun.source.util.TreeScanner<Void, Void>() {
            private void external(Tree node) {
                Element target = source.element(node);
                var owner = asOwner(target.getEnclosingElement());
                boolean local = source.trees().getPath(owner) != null;
                require(local || switch (owner.getQualifiedName().toString()) {
                    case "java.lang.Object", "java.lang.IllegalStateException" ->
                        target.getKind() == ElementKind.CONSTRUCTOR;
                    case "java.lang.Integer" -> target.getSimpleName().contentEquals("intValue");
                    case "java.lang.Math" -> target.getSimpleName().contentEquals("abs");
                    default -> false;
                }, "Unverified call from a companion declaration");
            }

            private TypeElement asOwner(Element enclosing) {
                require(enclosing instanceof TypeElement, "Unverified companion owner");
                return (TypeElement) enclosing;
            }

            @Override public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
                external(node);
                return super.visitMethodInvocation(node, unused);
            }

            @Override public Void visitNewClass(NewClassTree node, Void unused) {
                external(node);
                return super.visitNewClass(node, unused);
            }

            @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                throw new IllegalArgumentException("Unverified companion member reference");
            }

            @Override public Void visitMethod(MethodTree node, Void unused) {
                require(!node.getModifiers().getFlags().contains(Modifier.NATIVE), "Unexpected native companion");
                return super.visitMethod(node, unused);
            }

            @Override public Void visitAnnotation(AnnotationTree node, Void unused) {
                var type = asOwner(source.element(node.getAnnotationType())).getQualifiedName().toString();
                require(type.startsWith("java.lang.") || type.startsWith("javax.annotation."),
                    "Unverified discovery annotation on a companion");
                return super.visitAnnotation(node, unused);
            }
        }.scan(source.declarations(), null);
    }

    Plan verify() {
        var type = as(ClassTree.class, unit.declarations().getTypeDecls().get(0));
        var owner = as(TypeElement.class, unit.element(type));
        require(type.getKind() == Tree.Kind.CLASS && type.getModifiers().getAnnotations().isEmpty()
            && owner.getModifiers().equals(Set.of(Modifier.PUBLIC)) && type.getTypeParameters().isEmpty()
            && type.getExtendsClause() == null && type.getImplementsClause().isEmpty()
            && type.getMembers().size() == 2, "Expected a single independent instance listener");
        var ctor = as(MethodTree.class, type.getMembers().get(0));
        require(unit.element(ctor).getKind() == ElementKind.CONSTRUCTOR
            && unit.trees().getSourcePositions().getEndPosition(unit.declarations(), ctor) < 0,
            "Only the implicit constructor is allowed");
        var method = as(MethodTree.class, type.getMembers().get(1));
        var target = as(ExecutableElement.class, unit.element(method));
        require(target.getKind() == ElementKind.METHOD && target.getModifiers().equals(Set.of(Modifier.PUBLIC))
            && target.getReturnType().getKind() == TypeKind.VOID && method.getThrows().isEmpty()
            && method.getTypeParameters().isEmpty() && method.getReceiverParameter() == null
            && method.getBody() != null && !target.isVarArgs(), "Expected one public instance subscriber");
        var marker = one(method.getModifiers().getAnnotations());
        require(marker.getArguments().isEmpty() && marker.getAnnotationType() instanceof IdentifierTree
            && unit.element(marker.getAnnotationType()).equals(unit.binary(bus + "SubscribeEvent")),
            "Explicit event priority, alternate buses or canceled-event policies are not inferred");
        var parameter = one(method.getParameters());
        direct(parameter, event, false);
        rewrite(parameter.getType(), "DrawBlockHighlightEvent", "DrawHighlightEvent");
        var callback = imports();
        var evt = parameter.getName().toString();
        proof.add("client:" + owner.getQualifiedName() + "#" + method.getName() + ":" + evt);

        var body = method.getBody().getStatements();
        require(body.size() == 2, "Only a final target and a guarded block lookup are supported");
        var ray = as(VariableTree.class, body.get(0));
        direct(ray, RAY, true);
        receiver(call(ray.getInitializer(), event, "getTarget", RAY), parameter);
        String hit = ray.getName().toString();
        var guarded = as(IfTree.class, body.get(1));
        var condition = as(ParenthesizedTree.class, guarded.getCondition()).getExpression();
        var and = as(BinaryTree.class, condition);
        require(and.getKind() == Tree.Kind.CONDITIONAL_AND, "Require short-circuiting block checks");
        if (old) {
            var test = as(BinaryTree.class, and.getLeftOperand());
            require(test.getKind() == Tree.Kind.NOT_EQUAL_TO && test.getRightOperand().getKind() == Tree.Kind.NULL_LITERAL,
                "A direct null guard is required");
            receiver(test.getLeftOperand(), ray);
            rewrite(test, hit + " != null", hit + " instanceof " + HIT);
        } else {
            instance(and.getLeftOperand(), ray, unit.binary(HIT));
        }
        var kind = as(BinaryTree.class, and.getRightOperand());
        require(kind.getKind() == Tree.Kind.EQUAL_TO, "Require a positive block-hit comparison");
        var label = as(MemberSelectTree.class, kind.getRightOperand());
        member(label, RAY + ".Type", "BLOCK", ElementKind.ENUM_CONSTANT);
        require(label.toString().equals("RayTraceResult.Type.BLOCK"), "Only the literal block tag is supported");
        if (old) {
            var field = as(MemberSelectTree.class, kind.getLeftOperand());
            member(field, RAY, "typeOfHit", ElementKind.FIELD);
            receiver(field.getExpression(), ray);
            rewrite(field, hit + ".typeOfHit", hit + ".getType()");
        } else {
            receiver(call(kind.getLeftOperand(), RAY, "getType", RAY + ".Type"), ray);
        }

        var guardedBody = block(guarded, old ? 4 : 6);
        int offset = old ? 0 : 2;
        var world = as(VariableTree.class, guardedBody.get(offset));
        direct(world, WORLD, true);
        var field = as(MemberSelectTree.class, world.getInitializer());
        member(field, ENTITY, "world", ElementKind.FIELD);
        if (old) {
            receiver(call(field.getExpression(), event, "getPlayer", "net.minecraft.entity.player.EntityPlayer"), parameter);
            var assignment = "final World " + world.getName() + " = ";
            var indent = indentation(world);
            rewrite(world, assignment + evt + ".getPlayer().world;",
                "final " + ENTITY + " " + VIEW + " = " + evt + ".getInfo().getRenderViewEntity();" + indent
                + "if (" + VIEW + " != null && !(" + VIEW + " instanceof " + PLAYER + ")) return;" + indent
                + assignment + VIEW + ".world;");
        } else {
            var camera = as(VariableTree.class, guardedBody.get(0));
            direct(camera, ENTITY, true);
            require(camera.getName().contentEquals(VIEW), "Unexpected view binding");
            var info = call(camera.getInitializer(), INFO, "getRenderViewEntity", ENTITY);
            receiver(call(info, event, "getInfo", INFO), parameter);
            var skip = as(IfTree.class, guardedBody.get(1));
            var check = as(BinaryTree.class, as(ParenthesizedTree.class, skip.getCondition()).getExpression());
            var present = as(BinaryTree.class, check.getLeftOperand());
            require(check.getKind() == Tree.Kind.CONDITIONAL_AND && present.getKind() == Tree.Kind.NOT_EQUAL_TO
                && present.getRightOperand().getKind() == Tree.Kind.NULL_LITERAL, "Preserve the null camera fault");
            receiver(present.getLeftOperand(), camera);
            var guard = as(UnaryTree.class, check.getRightOperand());
            require(guard.getKind() == Tree.Kind.LOGICAL_COMPLEMENT && skip.getElseStatement() == null
                && skip.getThenStatement() instanceof ReturnTree r && r.getExpression() == null,
                "A non-player camera must not reach the callback");
            instance(as(ParenthesizedTree.class, guard.getExpression()).getExpression(), camera, unit.binary(PLAYER));
            receiver(field.getExpression(), camera);
        }

        var pos = as(VariableTree.class, guardedBody.get(offset + 1));
        direct(pos, POS, true);
        if (old) {
            receiver(call(pos.getInitializer(), RAY, "getBlockPos", POS), ray);
            rewrite(pos.getInitializer(), hit + ".getBlockPos()", "((" + HIT + ")" + hit + ").getPos()");
        } else {
            cast(call(pos.getInitializer(), HIT, "getPos", POS), ray, unit.binary(HIT));
        }
        var block = as(VariableTree.class, guardedBody.get(offset + 2));
        direct(block, BLOCK, true);
        var lookup = call(block.getInitializer(), old ? "net.minecraft.block.state.IBlockState" :
            "net.minecraft.block.AbstractBlock.AbstractBlockState", "getBlock", BLOCK);
        receiver(call(lookup, WORLD, "getBlockState", old ? "net.minecraft.block.state.IBlockState" :
            "net.minecraft.block.BlockState", pos), world);

        var branch = as(IfTree.class, guardedBody.get(offset + 3));
        instance(as(ParenthesizedTree.class, branch.getCondition()).getExpression(), block, callback);
        var dispatch = block(branch, 2);
        var result = as(VariableTree.class, dispatch.get(0));
        direct(result, "boolean", true);
        var invoke = as(MethodInvocationTree.class, result.getInitializer());
        var predicate = as(ExecutableElement.class, unit.element(invoke));
        require(callback.equals(predicate.getEnclosingElement()) && predicate.getModifiers().equals(
            Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)) && predicate.getReturnType().getKind() == TypeKind.BOOLEAN
            && one(callback.getEnclosedElements()).equals(predicate), "Unverified selection predicate");
        require(types(predicate).equals(List.of(WORLD, POS, event)), "Unexpected predicate slots");
        cast(selector(invoke, world, pos, parameter), block, callback);
        var apply = as(ExpressionStatementTree.class, dispatch.get(1));
        receiver(call(apply.getExpression(), bus + "Event", "setCanceled", "void", result), parameter);
        proof.add("predicate:" + callback.getQualifiedName() + "#" + predicate.getSimpleName());
        for (var slot : List.of(ray, world, pos, block, result)) proof.add("local:" + slot.getName());
        edits.sort(Comparator.comparingInt(Edit::start));
        require(edits.size() == (old ? 7 : 0), "Missing dispatch substitutions");
        return new Plan(List.copyOf(edits), List.copyOf(proof));
    }

    private TypeElement imports() {
        var wanted = new HashSet<>(Set.of(BLOCK, POS, WORLD, RAY, event, bus + "SubscribeEvent"));
        TypeElement callback = null;
        for (var line : unit.declarations().getImports()) {
            var name = line.getQualifiedIdentifier();
            var type = as(TypeElement.class, unit.element(name));
            require(!line.isStatic() && type.getNestingKind() == NestingKind.TOP_LEVEL,
                "Only direct explicit imports are supported");
            var fqn = type.getQualifiedName().toString();
            if (wanted.remove(fqn)) {
                require(type.equals(unit.binary(fqn)), "The physical client must use the native owner");
                if (fqn.equals(event)) rewrite(name, event, NEW_EVENT);
                if (fqn.equals(bus + "SubscribeEvent")) rewrite(name, fqn, NEW_BUS + "SubscribeEvent");
            } else {
                var declaration = unit.trees().getPath(type);
                require(callback == null && declaration != null && type.getKind() == ElementKind.INTERFACE
                    && selected.contains(Path.of(declaration.getCompilationUnit().getSourceFile().toUri())),
                    "The highlight predicate must belong to the same source transaction");
                callback = type;
            }
        }
        require(wanted.isEmpty() && callback != null, "Incomplete dispatch imports");
        return callback;
    }

    private void direct(VariableTree variable, String expected, boolean local) {
        require(variable.getModifiers().getAnnotations().isEmpty()
            && variable.getModifiers().getFlags().equals(local ? Set.of(Modifier.FINAL) : Set.of())
            && unit.element(variable).asType().toString().equals(expected)
            && (expected.equals("boolean") ? variable.getType().getKind() == Tree.Kind.PRIMITIVE_TYPE
            : unit.element(variable.getType()).equals(unit.binary(expected))),
            "Unexpected parameter or local " + expected);
    }

    private ExpressionTree call(Tree tree, String owner, String name, String result, VariableTree... args) {
        var invoke = as(MethodInvocationTree.class, tree);
        var method = as(ExecutableElement.class, unit.element(invoke));
        member(invoke, owner, name, ElementKind.METHOD);
        require(method.getModifiers().contains(Modifier.PUBLIC) && !method.getModifiers().contains(Modifier.STATIC)
            && method.getReturnType().toString().equals(result)
            && types(method).equals(Arrays.stream(args).map(v -> unit.element(v).asType().toString()).toList()),
            "Expected native, unadapted " + name + " descriptor");
        return selector(invoke, args);
    }

    private List<String> types(ExecutableElement method) {
        return method.getParameters().stream().map(v -> v.asType().toString()).toList();
    }

    private ExpressionTree selector(MethodInvocationTree invocation, VariableTree... args) {
        require(invocation.getTypeArguments().isEmpty() && invocation.getArguments().size() == args.length,
            "Unexpected explicit type arguments or arity");
        for (int i = 0; i < args.length; i++) receiver(invocation.getArguments().get(i), args[i]);
        return as(MemberSelectTree.class, invocation.getMethodSelect()).getExpression();
    }

    private void member(Tree node, String owner, String name, ElementKind kind) {
        Element symbol = unit.element(node);
        require(symbol.getKind() == kind && symbol.getSimpleName().contentEquals(name)
            && symbol.getEnclosingElement().equals(unit.binary(owner)), "Expected " + owner + "." + name);
    }

    private void instance(Tree expression, VariableTree local, TypeElement expected) {
        var test = as(InstanceOfTree.class, expression);
        require(unit.element(test.getType()).equals(expected), "Unexpected instance guard");
        receiver(test.getExpression(), local);
    }

    private void cast(Tree expression, VariableTree local, TypeElement expected) {
        var cast = as(TypeCastTree.class, as(ParenthesizedTree.class, expression).getExpression());
        require(unit.element(cast.getType()).equals(expected), "Unexpected guarded cast");
        receiver(cast.getExpression(), local);
    }

    private void receiver(Tree expression, VariableTree local) {
        require(expression instanceof IdentifierTree && unit.element(expression).equals(unit.element(local)),
            "Arguments and receivers must retain their original local identities");
    }

    private static List<? extends StatementTree> block(IfTree guarded, int n) {
        var statements = as(BlockTree.class, guarded.getThenStatement()).getStatements();
        require(guarded.getElseStatement() == null && statements.size() == n, "No extra behavior in a guarded block");
        return statements;
    }

    private String indentation(Tree tree) {
        int start = Math.toIntExact(unit.trees().getSourcePositions().getStartPosition(unit.declarations(), tree));
        String src = unit.source();
        int line = src.lastIndexOf('\n', start - 1) + 1;
        String gap = src.substring(line, start);
        require(gap.isBlank(), "Use a standalone camera assignment");
        return (line >= 2 && src.charAt(line - 2) == '\r' ? "\r\n" : "\n") + gap;
    }

    private void rewrite(Tree tree, String before, String after) {
        if (old) edits.add(unit.span(tree, before, after));
    }

    private static <T> T one(List<? extends T> list) {
        require(list.size() == 1, "Expected exactly one element");
        return list.get(0);
    }

    private static <T> T as(Class<T> type, Object tree) {
        require(type.isInstance(tree), "Unexpected dispatch node: expected " + type.getSimpleName());
        return type.cast(tree);
    }
}
