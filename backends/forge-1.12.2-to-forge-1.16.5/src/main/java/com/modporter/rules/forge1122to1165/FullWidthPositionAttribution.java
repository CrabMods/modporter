package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Three independent signed ints are not a packed long, a ZigZag tuple or a bounded string frame. */
final class FullWidthPositionAttribution {
    private static final String BUF = "io.netty.buffer.ByteBuf";
    private static final String LEGACY = "net.minecraftforge.fml.common.network.ByteBufUtils";
    private static final String PACKET = "net.minecraft.network.PacketBuffer";
    private static final String POSITION = "net.minecraft.util.math.BlockPos";
    private static final String OLD_VECTOR = "net.minecraft.util.math.Vec3i";
    private static final String NEW_VECTOR = "net.minecraft.util.math.vector.Vector3i";
    private static final String UUID = "java.util.UUID";
    private static final List<String> AXES = List.of("getX", "getY", "getZ");
    private static final List<String> HALVES = List.of("getMostSignificantBits", "getLeastSignificantBits");

    private FullWidthPositionAttribution() {}

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> source,
                                   Set<Path> files, boolean legacy) throws IOException {
        return session.compile(binaries, source, files, legacy, FullWidthPositionAttribution::verify);
    }

    private static Plan verify(Unit unit, boolean legacy) {
        var node = (ClassTree) unit.declarations().getTypeDecls().get(0);
        var owner = (TypeElement) unit.element(node);
        require(node.getKind() == Tree.Kind.CLASS && node.getModifiers().getAnnotations().isEmpty() &&
            node.getTypeParameters().isEmpty() && node.getImplementsClause().isEmpty() &&
            node.getExtendsClause() == null && !owner.getModifiers().contains(Modifier.ABSTRACT),
            "Expected a standalone position codec");
        var edits = new ArrayList<Edit>();
        var types = new LinkedHashSet<Element>();
        var utility = unit.binary(legacy ? LEGACY : PACKET);
        for (var entry : unit.declarations().getImports()) {
            var name = entry.getQualifiedIdentifier();
            require(!entry.isStatic() && !name.toString().endsWith(".*"), "Only explicit codec imports are allowed");
            var imported = unit.element(name);
            require(types.add(imported) && Set.of(utility, unit.binary(BUF), unit.binary(POSITION),
                unit.binary(UUID)).contains(imported), "Unexpected position codec dependency");
            if (utility.equals(imported)) edits.add(unit.span(name, legacy ? LEGACY : PACKET, PACKET));
        }
        require(types.containsAll(Set.of(utility, unit.binary(BUF), unit.binary(POSITION))),
            "Missing position, buffer or codec dependency");
        var evidence = new ArrayList<String>();
        evidence.add("owner:" + owner.getQualifiedName());
        var roles = new LinkedHashSet<String>();
        for (var member : node.getMembers()) {
            require(member instanceof MethodTree, "Only static read/write pairs are supported");
            var method = (MethodTree) member;
            var symbol = (ExecutableElement) unit.element(method);
            if (symbol.getKind() == ElementKind.CONSTRUCTOR) {
                require(unit.trees().getSourcePositions().getEndPosition(unit.declarations(), method) < 0,
                    "An explicit constructor is outside the codec proof");
                continue;
            }
            var args = symbol.getParameters();
            require(method.getBody() != null && symbol.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
                !symbol.isVarArgs() && symbol.getTypeParameters().isEmpty() && method.getReceiverParameter() == null &&
                method.getThrows().isEmpty() && method.getModifiers().getAnnotations().isEmpty() &&
                (args.size() == 1 || args.size() == 2) && same(unit, args.get(0).asType(), BUF),
                "Expected a public static ByteBuf method");
            boolean write = args.size() == 2;
            if (write) require(symbol.getReturnType().getKind() == TypeKind.VOID, "Writer must return void");
            var carrier = write ? args.get(1).asType() : symbol.getReturnType();
            boolean uuid = same(unit, carrier, UUID);
            require(uuid ? types.contains(unit.binary(UUID)) : same(unit, carrier, POSITION),
                "Unexpected position codec argument or result");
            String kind = (uuid ? "uuid" : "xyz") + (write ? ":out" : ":in");
            require(roles.add(kind), "Duplicate packet role");
            evidence.add(kind + ":" + symbol + ":" + symbol.getReturnType());
            var statements = method.getBody().getStatements();
            var buffer = args.get(0);
            if (write) {
                var getters = uuid ? HALVES : AXES;
                require(statements.size() == getters.size(), "Unexpected number of packet writes");
                for (int i = 0; i < getters.size(); i++) {
                    require(statements.get(i) instanceof ExpressionStatementTree, "Only direct packet writes");
                    var expression = ((ExpressionStatementTree) statements.get(i)).getExpression();
                    if (uuid) {
                        var op = call(unit, expression, BUF, "writeLong", 1);
                        direct(unit, receiver(op), buffer);
                        readField(unit, op.getArguments().get(0), args.get(1), UUID, getters.get(i));
                    } else {
                        transfer(unit, expression, buffer, args.get(1), getters.get(i), legacy, edits);
                    }
                }
            } else {
                require(statements.size() == (uuid ? 1 : 4) &&
                    statements.get(statements.size() - 1) instanceof ReturnTree, "Expected one direct packet result");
                var result = ((ReturnTree) statements.get(statements.size() - 1)).getExpression();
                var constructor = construct(unit, result, uuid ? UUID : POSITION, uuid ? 2 : 3);
                var parameters = ((ExecutableElement) unit.element(constructor)).getParameters();
                for (int i = 0; i < parameters.size(); i++) {
                    require(parameters.get(i).asType().getKind() == (uuid ? TypeKind.LONG : TypeKind.INT),
                        "Only the original integral constructor may be used");
                    if (uuid) {
                        var op = call(unit, constructor.getArguments().get(i), BUF, "readLong", 0);
                        direct(unit, receiver(op), buffer);
                    } else {
                        require(statements.get(i) instanceof VariableTree, "Each axis needs a fresh local");
                        var local = (VariableTree) statements.get(i);
                        var variable = unit.element(local);
                        require(variable.asType().getKind() == TypeKind.INT, "Position component must be int");
                        transfer(unit, local.getInitializer(), buffer, null, null, legacy, edits);
                        direct(unit, constructor.getArguments().get(i), variable);
                    }
                }
            }
        }
        require(roles.containsAll(Set.of("xyz:in", "xyz:out")) &&
            roles.size() == (types.contains(unit.binary(UUID)) ? 4 : 2),
            "Both position directions and any UUID companions must be closed");
        return new Plan(legacy ? List.copyOf(edits) : List.of(), List.copyOf(evidence));
    }

    private static void transfer(Unit unit, ExpressionTree expression, VariableElement input, VariableElement position,
                                 String getter, boolean legacy, List<Edit> edits) {
        boolean write = position != null;
        String name = write ? "writeVarInt" : "readVarInt";
        String value = write ? position.getSimpleName() + "." + getter + "()" : "";
        String old = "ByteBufUtils." + name + "(" + input.getSimpleName() + (write ? ", " + value : "") + ", 5)";
        String next = "new PacketBuffer(" + input.getSimpleName() + ")." + name + "(" + value + ")";
        var call = call(unit, expression, legacy ? LEGACY : PACKET, name, (legacy ? 2 : 0) + (write ? 1 : 0));
        var method = (ExecutableElement) unit.element(call);
        var args = call.getArguments();
        require(method.getModifiers().contains(Modifier.STATIC) == legacy &&
            (write ? (legacy ? method.getReturnType().getKind() == TypeKind.VOID :
                same(unit, method.getReturnType(), PACKET)) : method.getReturnType().getKind() == TypeKind.INT),
            "Invalid native full-width VarInt method");
        if (legacy) {
            require(unit.binary(LEGACY).equals(unit.element(receiver(call))) &&
                same(unit, method.getParameters().get(0).asType(), BUF) &&
                method.getParameters().get(args.size() - 1).asType().getKind() == TypeKind.INT &&
                args.get(args.size() - 1) instanceof LiteralTree cap && Integer.valueOf(5).equals(cap.getValue()),
                "Narrower or dynamic VarInt caps need a separate wire contract");
            direct(unit, args.get(0), input);
        } else {
            var wrapper = construct(unit, receiver(call), PACKET, 1);
            var factory = (ExecutableElement) unit.element(wrapper);
            require(same(unit, factory.getParameters().get(0).asType(), BUF), "Unbound native ByteBuf wrapper");
            direct(unit, wrapper.getArguments().get(0), input);
        }
        if (write) {
            int index = legacy ? 1 : 0;
            require(method.getParameters().get(index).asType().getKind() == TypeKind.INT, "Non-int wire write");
            readField(unit, args.get(index), position, legacy ? OLD_VECTOR : NEW_VECTOR, getter);
        }
        edits.add(unit.span(expression, legacy ? old : next, next));
    }

    private static boolean same(Unit unit, TypeMirror type, String owner) {
        return unit.task().getTypes().isSameType(type, unit.binary(owner).asType());
    }

    private static void direct(Unit unit, ExpressionTree argument, Element local) {
        require(argument instanceof IdentifierTree && unit.element(argument).equals(local),
            "Packet local, axis order or buffer identity changed");
    }

    private static void readField(Unit unit, ExpressionTree node, Element local, String owner, String name) {
        var getter = call(unit, node, owner, name, 0);
        var method = (ExecutableElement) unit.element(getter);
        require(!method.getModifiers().contains(Modifier.STATIC) &&
            method.getReturnType().getKind() == (owner.equals(UUID) ? TypeKind.LONG : TypeKind.INT),
            "Non-integral getter");
        direct(unit, receiver(getter), local);
    }

    private static ExpressionTree receiver(MethodInvocationTree call) {
        require(call.getMethodSelect() instanceof MemberSelectTree, "Expected a qualified packet method");
        return ((MemberSelectTree) call.getMethodSelect()).getExpression();
    }

    private static MethodInvocationTree call(Unit unit, ExpressionTree node, String owner, String name, int arity) {
        require(node instanceof MethodInvocationTree, "Expected a direct packet operation: " + name);
        var invocation = (MethodInvocationTree) node;
        var m = (ExecutableElement) unit.element(invocation);
        require(unit.binary(owner).equals(m.getEnclosingElement()) && m.getSimpleName().contentEquals(name) &&
            m.getModifiers().contains(Modifier.PUBLIC) && !m.isVarArgs() && invocation.getTypeArguments().isEmpty() &&
            invocation.getArguments().size() == arity && m.getParameters().size() == arity, "Unverified operation: " + name);
        return invocation;
    }

    private static NewClassTree construct(Unit unit, ExpressionTree node, String owner, int arity) {
        require(node instanceof NewClassTree, "Expected a fresh native packet value");
        var creation = (NewClassTree) node;
        var constructor = (ExecutableElement) unit.element(creation);
        require(creation.getClassBody() == null && creation.getEnclosingExpression() == null &&
            creation.getTypeArguments().isEmpty() && creation.getArguments().size() == arity &&
            unit.binary(owner).equals(constructor.getEnclosingElement()) &&
            constructor.getModifiers().contains(Modifier.PUBLIC) && constructor.getParameters().size() == arity &&
            !constructor.isVarArgs(), "Not a direct native packet constructor");
        return creation;
    }
}
