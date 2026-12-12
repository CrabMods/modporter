package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Prove both directions of the assignment from a native ordinal to a wire bit.
 * Never infer the mask or the position of a bit from a helper's name. */
final class DirectionBitEncoding {
    private DirectionBitEncoding() {}

    static ExecutableElement bind(Unit caller, MethodInvocationTree call) {
        require(call.getMethodSelect() instanceof MemberSelectTree && call.getTypeArguments().isEmpty(),
            "Expected an unevaluated source helper");
        var select = (MemberSelectTree) call.getMethodSelect();
        var op = (ExecutableElement) caller.element(select);
        var owner = op.getEnclosingElement();
        require(select.getExpression() instanceof IdentifierTree && owner.equals(caller.element(select.getExpression())) &&
            op.getModifiers().contains(Modifier.STATIC) && caller.trees().getPath(op) != null &&
            op.getTypeParameters().isEmpty() && !op.isVarArgs() && op.getThrownTypes().isEmpty() &&
            op.getParameters().size() == 1 && caller.trees().getTree(op).getBody() != null &&
            owner.getEnclosedElements().stream().filter(e -> e.getKind() == ElementKind.METHOD &&
                e.getSimpleName().equals(op.getSimpleName())).count() == 1, "Unverified or overloaded bit helper");
        return op;
    }

    static void checkMask(Unit caller, ExecutableElement op) {
        var steps = caller.trees().getTree(op).getBody().getStatements();
        require(steps.size() == 1 && steps.get(0) instanceof ReturnTree ret &&
            ret.getExpression() instanceof NewClassTree factory && factory.getArguments().size() == 1 &&
            factory.getArguments().get(0) instanceof BinaryTree and && and.getKind() == Tree.Kind.AND &&
            literal(and.getRightOperand(), 63), "Only the six-bit iterator can decode a byte");
        // StockDirectionTableAttribution independently proves the argument's identity, the
        // private cursor class, its erased return path, and the native shared array read.
    }

    private static boolean literal(Tree expression, int value) {
        return expression instanceof LiteralTree number && Integer.valueOf(value).equals(number.getValue());
    }

    private static boolean named(Unit context, Tree node, Element symbol) {
        return node instanceof IdentifierTree && context.element(node).equals(symbol);
    }

    private static boolean enumeration(Unit u, TypeMirror type) {
        return type instanceof DeclaredType t && t.asElement().equals(u.binary("java.lang.Enum")) &&
            t.getTypeArguments().size() == 1 && t.getTypeArguments().get(0) instanceof WildcardType any &&
            any.getSuperBound() == null && any.getExtendsBound() == null;
    }

    private static boolean ordinal(Unit u, ExpressionTree expression, Element current) {
        return expression instanceof MethodInvocationTree call && call.getArguments().isEmpty() &&
            call.getTypeArguments().isEmpty() && call.getMethodSelect() instanceof MemberSelectTree select &&
            named(u, select.getExpression(), current) && select.getIdentifier().contentEquals("ordinal") &&
            u.element(select).getEnclosingElement().equals(u.binary("java.lang.Enum"));
    }

    static void checkOrdinals(Unit caller, ExecutableElement op) {
        var unit = new Unit(caller.task(), caller.trees(), caller.trees().getPath(op).getCompilationUnit(), "");
        var source = op.getParameters().get(0);
        require(op.getReturnType().getKind() == TypeKind.INT && source.asType() instanceof DeclaredType set &&
            set.asElement().equals(unit.binary("java.util.Set")) && set.getTypeArguments().size() == 1 &&
            set.getTypeArguments().get(0) instanceof WildcardType any && enumeration(unit, any.getExtendsBound()),
            "Expected a source encoder from a set of enums to an integer");
        var steps = unit.trees().getTree(op).getBody().getStatements();
        require(steps.size() == 3 && steps.get(0) instanceof VariableTree start &&
            literal(start.getInitializer(), 0) && unit.element(start).asType().getKind() == TypeKind.INT &&
            steps.get(1) instanceof EnhancedForLoopTree && steps.get(2) instanceof ReturnTree end &&
            named(unit, end.getExpression(), unit.element(start)), "Unexpected accumulator or iteration");
        var acc = unit.element(steps.get(0));
        var loop = (EnhancedForLoopTree) steps.get(1);
        var current = unit.element(loop.getVariable());
        require(named(unit, loop.getExpression(), source) && enumeration(unit, current.asType()) &&
            loop.getStatement() instanceof BlockTree, "Only a direct traversal of the input set is supported");
        var body = ((BlockTree) loop.getStatement()).getStatements();
        if (body.size() == 1) {
            require(body.get(0) instanceof ExpressionStatementTree line &&
                line.getExpression() instanceof CompoundAssignmentTree assign &&
                assign.getKind() == Tree.Kind.OR_ASSIGNMENT && named(unit, assign.getVariable(), acc) &&
                assign.getExpression() instanceof BinaryTree shift && shift.getKind() == Tree.Kind.LEFT_SHIFT &&
                literal(shift.getLeftOperand(), 1) && ordinal(unit, shift.getRightOperand(), current),
                "Expected one bit per original ordinal");
            return;
        }
        require((body.size() == 2 || body.size() == 3) && body.get(0) instanceof VariableTree local &&
            unit.element(local).asType().getKind() == TypeKind.INT && ordinal(unit, local.getInitializer(), current),
            "The bit index must come directly from this enum");
        var bit = unit.element(body.get(0));
        if (body.size() == 3) verifyLimit(unit, body.get(1), bit, current);
        require(body.get(body.size() - 1) instanceof ExpressionStatementTree line &&
            line.getExpression() instanceof AssignmentTree assign && named(unit, assign.getVariable(), acc) &&
            assign.getExpression() instanceof MethodInvocationTree, "Expected the original accumulator update");
        var assignment = (AssignmentTree) ((ExpressionStatementTree) body.get(body.size() - 1)).getExpression();
        var update = (MethodInvocationTree) assignment.getExpression();
        var add = (ExecutableElement) unit.element(update.getMethodSelect());
        var args = add.getParameters();
        require(update.getMethodSelect() instanceof IdentifierTree && update.getTypeArguments().isEmpty() &&
            add.getEnclosingElement().equals(op.getEnclosingElement()) && add.getModifiers().contains(Modifier.STATIC) &&
            add.getReturnType().getKind() == TypeKind.INT && args.size() == 2 &&
            args.stream().allMatch(p -> p.asType().getKind() == TypeKind.INT) && update.getArguments().size() == 2 &&
            named(unit, update.getArguments().get(0), acc) && named(unit, update.getArguments().get(1), bit) &&
            unit.trees().getTree(add).getBody() != null, "Expected an integer pair for the bit setter");
        var setter = unit.trees().getTree(add).getBody().getStatements();
        require(setter.size() == 1 && setter.get(0) instanceof ReturnTree result &&
            result.getExpression() instanceof BinaryTree or && or.getKind() == Tree.Kind.OR &&
            named(unit, or.getLeftOperand(), args.get(0)), "Expected a direct bitwise union");
        var rhs = ((BinaryTree) ((ReturnTree) setter.get(0)).getExpression()).getRightOperand();
        while (rhs instanceof ParenthesizedTree wrapped) rhs = wrapped.getExpression();
        require(rhs instanceof BinaryTree shift && shift.getKind() == Tree.Kind.LEFT_SHIFT &&
            literal(shift.getLeftOperand(), 1) && named(unit, shift.getRightOperand(), args.get(1)),
            "Expected a single bit at the original ordinal");
    }

    private static void verifyLimit(Unit u, StatementTree statement, Element bit, Element value) {
        require(statement instanceof ExpressionStatementTree line && line.getExpression() instanceof MethodInvocationTree,
            "Unexpected work before the bit setter");
        var call = (MethodInvocationTree) ((ExpressionStatementTree) statement).getExpression();
        var guard = u.binary("com.google.common.base.Preconditions");
        var args = call.getArguments();
        require(call.getMethodSelect() instanceof MemberSelectTree method && named(u, method.getExpression(), guard) &&
            u.element(method).getEnclosingElement().equals(guard) && method.getIdentifier().contentEquals("checkArgument") &&
            args.size() == 3 && args.get(0) instanceof BinaryTree test && test.getKind() == Tree.Kind.LESS_THAN &&
            named(u, test.getLeftOperand(), bit) && test.getRightOperand() instanceof MemberSelectTree width &&
            named(u, width.getExpression(), u.binary("java.lang.Integer")) && width.getIdentifier().contentEquals("SIZE") &&
            args.get(1) instanceof LiteralTree text && text.getValue() instanceof String &&
            args.get(2) instanceof MethodInvocationTree token && token.getArguments().isEmpty() &&
            token.getMethodSelect() instanceof MemberSelectTree name && named(u, name.getExpression(), value) &&
            name.getIdentifier().contentEquals("getClass") && u.element(name).getEnclosingElement().equals(u.binary("java.lang.Object")),
            "Unexpected observer of the enum or ordinal");
    }
}
