package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** A nullable UUID inside a child compound is not the target's native UUID tag. */
final class EmbeddedUuidFrame {
    static final String CONSTANTS = "net.minecraftforge.common.util.Constants";
    private static final String NBT = "net.minecraft.nbt.";
    private static final String COMPOUND = "CompoundNBT";
    private static final String LEGACY = "NBTTagCompound";
    private static final String KIND = "Constants.NBT.TAG_COMPOUND";

    private final Unit unit;
    private final VariableElement field;
    private final boolean old;
    private final TypeElement uuid, tag, text, packet, netty;
    private final List<Edit> edits;
    private final List<String> evidence;
    private List<String> keys;

    EmbeddedUuidFrame(Unit unit, VariableElement field, boolean old, List<Edit> edits, List<String> evidence) {
        this.unit = unit;
        this.field = field;
        this.old = old;
        this.edits = edits;
        this.evidence = evidence;
        uuid = unit.binary("java.util.UUID");
        tag = unit.binary(NBT + (old ? LEGACY : COMPOUND));
        text = unit.binary("java.lang.String");
        packet = unit.binary("net.minecraft.network.PacketBuffer");
        netty = unit.binary("io.netty.buffer.ByteBuf");
    }

    boolean inspect(MethodTree tree, ExecutableElement operation, boolean wire) {
        var steps = tree.getBody().getStatements();
        require(steps.size() == 1 && steps.get(0) instanceof IfTree, "Expected one optional-value branch");
        var branch = (IfTree) steps.get(0);
        var source = operation.getParameters().get(0);
        var condition = branch.getCondition();
        while (condition instanceof ParenthesizedTree group) condition = group.getExpression();
        boolean read = condition instanceof MethodInvocationTree;
        if (!read) {
            require(condition instanceof BinaryTree comparison && comparison.getKind() == Tree.Kind.NOT_EQUAL_TO &&
                own(comparison.getLeftOperand()) && comparison.getRightOperand().getKind() == Tree.Kind.NULL_LITERAL,
                "Write guard must preserve the original null test");
        }
        var yes = block(branch.getThenStatement(), wire ? read ? 1 : 2 : 4);
        if (wire) {
            if (read) {
                var test = call(condition, source, packet, "readBoolean", 0);
                require(result(test) == TypeKind.BOOLEAN, "A packet must have a boolean presence flag");
                var value = call(assignment(yes.get(0)), source, packet, "readUniqueId", 0);
                require(returns(value, uuid), "Expected a native UUID read");
            } else {
                bool(yes.get(0), source, true);
                var put = call(expression(yes.get(1)), source, packet, "writeUniqueId", 1);
                require(returns(put, packet) && own(put.getArguments().get(0)),
                    "The present branch must send the original UUID");
            }
        } else {
            var key = operation.getParameters().get(1);
            var names = read ? readChild(condition, yes, source, key) : writeChild(yes, source, key);
            require(!names.get(0).equals(names.get(1)) && (keys == null || keys.equals(names)),
                "Both UUID halves require the same distinct keys in significance order");
            keys = names;
            evidence.add("high:" + names.get(0));
            evidence.add("low:" + names.get(1));
        }
        if (read) {
            require(assignment(block(branch.getElseStatement(), 1).get(0)).getKind() == Tree.Kind.NULL_LITERAL,
                "A missing value must reset the field");
        } else if (wire) {
            bool(block(branch.getElseStatement(), 1).get(0), source, false);
        } else require(branch.getElseStatement() == null, "Writing a null value must leave the compound untouched");
        return read;
    }

    private List<String> readChild(ExpressionTree condition, List<? extends StatementTree> steps,
                                   VariableElement receiver, VariableElement key) {
        var guard = call(condition, receiver, tag, old ? "hasKey" : "contains", 2);
        require(result(guard) == TypeKind.BOOLEAN && ref(guard.getArguments().get(0), key),
            "Compound type test must use the original key");
        var kind = guard.getArguments().get(1);
        if (old) {
            // Resolve the actual ConstantValue before dropping its now-unused import. No
            // evaluation of a receiver, guesses from a simple name or target SDK shim.
            require(kind instanceof MemberSelectTree member && member.getExpression() instanceof MemberSelectTree nested &&
                nested.getExpression() instanceof IdentifierTree root && unit.element(root).equals(unit.binary(CONSTANTS)) &&
                unit.element(nested).equals(unit.binary(CONSTANTS + ".NBT")) &&
                unit.element(member) instanceof VariableElement constant &&
                constant.getEnclosingElement().equals(unit.binary(CONSTANTS + ".NBT")) &&
                constant.getModifiers().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)) &&
                Integer.valueOf(10).equals(constant.getConstantValue()),
                "Expected the resolved publisher compound type constant");
            edits.add(unit.span(kind, KIND, "10"));
            rename(guard, "hasKey", "contains");
        } else require(kind instanceof LiteralTree literal && Integer.valueOf(10).equals(literal.getValue()),
            "The target must test exactly the compound type ID");
        var decl = local(steps.get(0));
        var child = compound(decl);
        var get = call(decl.getInitializer(), receiver, tag, old ? "getCompoundTag" : "getCompound", 1);
        require(returns(get, tag) && ref(get.getArguments().get(0), key), "Child read must reuse the tested key");
        rename(get, "getCompoundTag", "getCompound");
        var names = new ArrayList<String>();
        var halves = new ArrayList<Element>();
        for (int i = 1; i <= 2; i++) {
            var value = local(steps.get(i));
            var read = call(value.getInitializer(), child, tag, "getLong", 1);
            require(unit.element(value).asType().getKind() == TypeKind.LONG && result(read) == TypeKind.LONG,
                "Each UUID half must be read as a long");
            names.add(literal(read.getArguments().get(0)));
            halves.add(unit.element(value));
        }
        var assembled = allocation(assignment(steps.get(3)), uuid, 2);
        require(ref(assembled.getArguments().get(0), halves.get(0)) &&
            ref(assembled.getArguments().get(1), halves.get(1)), "UUID reconstruction changed half order");
        return names;
    }

    private List<String> writeChild(List<? extends StatementTree> steps, VariableElement receiver, VariableElement key) {
        var decl = local(steps.get(0));
        var child = compound(decl);
        var init = allocation(decl.getInitializer(), tag, 0);
        if (old) edits.add(unit.span(init.getIdentifier(), LEGACY, COMPOUND));
        var names = new ArrayList<String>();
        for (int i = 1; i <= 2; i++) {
            var put = call(expression(steps.get(i)), child, tag, old ? "setLong" : "putLong", 2);
            var value = call(put.getArguments().get(1), field, uuid,
                i == 1 ? "getMostSignificantBits" : "getLeastSignificantBits", 0);
            require(result(put) == TypeKind.VOID && result(value) == TypeKind.LONG,
                "Each UUID half must be written as a long");
            names.add(literal(put.getArguments().get(0)));
            rename(put, "setLong", "putLong");
        }
        var attach = call(expression(steps.get(3)), receiver, tag, old ? "setTag" : "put", 2);
        var parent = unit.binary(NBT + (old ? "NBTBase" : "INBT"));
        var target = (ExecutableElement) unit.element(attach.getMethodSelect());
        require(unit.task().getTypes().isSameType(target.getParameters().get(1).asType(), parent.asType()) &&
            (old ? result(attach) == TypeKind.VOID : returns(attach, parent)) &&
            ref(attach.getArguments().get(0), key) && ref(attach.getArguments().get(1), child),
            "Attach the fresh child once, under the incoming key, ignoring the target's return");
        rename(attach, "setTag", "put");
        return names;
    }

    private void bool(StatementTree step, Element receiver, boolean state) {
        var flag = call(expression(step), receiver, packet, "writeBoolean", 1);
        require((returns(flag, packet) || returns(flag, netty)) &&
            flag.getArguments().get(0) instanceof LiteralTree value && Boolean.valueOf(state).equals(value.getValue()),
            "Packet presence flag changed");
    }

    private List<? extends StatementTree> block(StatementTree branch, int width) {
        require(branch instanceof BlockTree block && block.getStatements().size() == width,
            "Unexpected work in optional UUID branch");
        return ((BlockTree) branch).getStatements();
    }

    private VariableElement compound(VariableTree variable) {
        var local = (VariableElement) unit.element(variable);
        require(variable.getType() instanceof IdentifierTree && unit.task().getTypes().isSameType(local.asType(), tag.asType()),
            "Expected a local native compound");
        if (old) edits.add(unit.span(variable.getType(), LEGACY, COMPOUND));
        return local;
    }

    private static VariableTree local(StatementTree step) {
        require(step instanceof VariableTree variable && variable.getModifiers().getAnnotations().isEmpty() &&
            variable.getInitializer() != null, "Expected an initialized local");
        return (VariableTree) step;
    }

    private static String literal(ExpressionTree key) {
        require(key instanceof LiteralTree value && value.getValue() instanceof String,
            "A UUID half needs a constant string key");
        return (String) ((LiteralTree) key).getValue();
    }

    private ExpressionTree assignment(StatementTree step) {
        var assign = expression(step);
        require(assign instanceof AssignmentTree assignment && own(assignment.getVariable()),
            "Assign only the original UUID field");
        return ((AssignmentTree) assign).getExpression();
    }

    private static ExpressionTree expression(StatementTree step) {
        require(step instanceof ExpressionStatementTree, "Expected direct optional UUID operation");
        return ((ExpressionStatementTree) step).getExpression();
    }

    private boolean own(ExpressionTree node) {
        return ref(node, field) || node instanceof MemberSelectTree member && member.getExpression() instanceof IdentifierTree id &&
            id.getName().contentEquals("this") && unit.element(member).equals(field);
    }

    private boolean ref(ExpressionTree node, Element declared) {
        return node instanceof IdentifierTree && unit.element(node).equals(declared);
    }

    private NewClassTree allocation(ExpressionTree node, TypeElement owner, int arity) {
        require(node instanceof NewClassTree n && n.getIdentifier() instanceof IdentifierTree &&
            n.getArguments().size() == arity && n.getTypeArguments().isEmpty() && n.getClassBody() == null &&
            n.getEnclosingExpression() == null && unit.element(n) instanceof ExecutableElement ctor &&
            ctor.getKind() == ElementKind.CONSTRUCTOR && ctor.getEnclosingElement().equals(owner),
            "Expected a direct native allocation");
        return (NewClassTree) node;
    }

    private MethodInvocationTree call(ExpressionTree node, Element receiver, TypeElement owner, String name, int arity) {
        require(node instanceof MethodInvocationTree, "Expected a resolved UUID method call");
        var call = (MethodInvocationTree) node;
        require(call.getMethodSelect() instanceof MemberSelectTree member &&
            ref(member.getExpression(), receiver) && member.getIdentifier().contentEquals(name) &&
            call.getTypeArguments().isEmpty() && call.getArguments().size() == arity &&
            unit.element(member) instanceof ExecutableElement op &&
            op.getModifiers().contains(Modifier.PUBLIC) && !op.getModifiers().contains(Modifier.STATIC) &&
            !op.isVarArgs() && (op.getEnclosingElement().equals(owner) ||
                owner.equals(packet) && op.getEnclosingElement().equals(netty)) &&
            (!owner.equals(tag) || unit.task().getTypes().isSameType(op.getParameters().get(0).asType(), text.asType())),
            "Unexpected UUID method, dispatch or receiver: " + name);
        return call;
    }

    private void rename(MethodInvocationTree call, String before, String after) {
        if (!old) return;
        var select = (MemberSelectTree) call.getMethodSelect();
        var scope = ((IdentifierTree) select.getExpression()).getName() + ".";
        edits.add(unit.span(select, scope + before, scope + after));
    }

    private TypeKind result(MethodInvocationTree call) {
        return ((ExecutableElement) unit.element(call.getMethodSelect())).getReturnType().getKind();
    }

    private boolean returns(MethodInvocationTree call, TypeElement owner) {
        var type = ((ExecutableElement) unit.element(call.getMethodSelect())).getReturnType();
        return unit.task().getTypes().isSameType(type, owner.asType());
    }
}
