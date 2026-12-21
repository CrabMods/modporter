package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Closed constructors only: vanilla rock and a rotated rock pillar, not a registration or save rewrite. */
final class SimpleRockAttribution {
    private static final String PREFIX = "net.minecraft.block.";
    private static final String BASE = PREFIX + "Block";
    private static final String OLD = PREFIX + "BlockRotatedPillar";
    private static final String NEW = PREFIX + "RotatedPillarBlock";
    private static final String SOUND = PREFIX + "SoundType";
    private static final String MATERIAL = PREFIX + "material.Material";
    private static final String PROPERTIES = PREFIX + "AbstractBlock.Properties";
    private static final String AXIS = "net.minecraft.util.Direction.Axis";
    private static final String STATE = "net.minecraft.state.StateHolder";
    private static final String SET_X = "this.setDefaultState(this.getDefaultState().with(" +
        "RotatedPillarBlock.AXIS, net.minecraft.util.Direction.Axis.X));";

    private SimpleRockAttribution() {}

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> source,
                                   Set<Path> selected, boolean legacy) throws IOException {
        return session.compile(binaries, source, selected, legacy, SimpleRockAttribution::verify);
    }

    private static Plan verify(Unit unit, boolean legacy) {
        var declarations = unit.declarations();
        var node = (ClassTree) declarations.getTypeDecls().get(0);
        var owner = (TypeElement) unit.element(node);
        require(node.getKind() == Tree.Kind.CLASS && node.getModifiers().getAnnotations().isEmpty() &&
            node.getTypeParameters().isEmpty() && node.getImplementsClause().isEmpty() &&
            node.getExtendsClause() instanceof IdentifierTree && node.getMembers().size() == 1 &&
            node.getMembers().get(0) instanceof MethodTree &&
            !owner.getModifiers().contains(Modifier.ABSTRACT), "Expected one concrete native block constructor");
        var parent = unit.element(node.getExtendsClause());
        boolean column = !parent.equals(unit.binary(BASE));
        String ancestor = column ? (legacy ? OLD : NEW) : BASE;
        require(parent.equals(unit.binary(ancestor)), "Unknown rock block ancestor");
        var edits = new ArrayList<Edit>();
        var allowed = new HashSet<>(Set.of(parent, unit.binary(MATERIAL), unit.binary(SOUND)));
        for (var entry : declarations.getImports()) {
            var id = entry.getQualifiedIdentifier();
            require(!entry.isStatic() && !id.toString().endsWith(".*"), "Only explicit block imports are supported");
            var symbol = unit.element(id);
            require(allowed.remove(symbol), "Unexpected block dependency");
            if (column && symbol.equals(parent)) edits.add(unit.span(id, ancestor, NEW));
        }
        require(allowed.isEmpty(), "Incomplete block dependencies");
        if (column) edits.add(unit.span(node.getExtendsClause(), parent.getSimpleName().toString(),
            "RotatedPillarBlock"));
        var constructor = (MethodTree) node.getMembers().get(0);
        var element = (ExecutableElement) unit.element(constructor);
        require(element.getKind() == ElementKind.CONSTRUCTOR && element.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
            constructor.getModifiers().getAnnotations().isEmpty() && constructor.getTypeParameters().isEmpty() &&
            constructor.getParameters().isEmpty() && constructor.getReceiverParameter() == null &&
            constructor.getThrows().isEmpty() && constructor.getBody() != null,
            "Expected a public, no-argument native block constructor");
        var statements = constructor.getBody().getStatements();
        require(statements.size() == (legacy ? 4 : column ? 2 : 1), "Unexpected constructor statement");
        var init = call(unit, statements.get(0), ancestor, "<init>", 1);
        var formal = ((ExecutableElement) unit.element(init)).getParameters().get(0).asType();
        require(unit.task().getTypes().isSameType(formal, unit.binary(legacy ? MATERIAL : PROPERTIES).asType()),
            "Unverified super constructor signature");
        float hardness;
        float resistance;
        if (legacy) {
            constant(unit, init.getArguments().get(0), MATERIAL, "ROCK");
            var sound = call(unit, statements.get(1), BASE, "setSoundType", 1);
            constant(unit, sound.getArguments().get(0), SOUND, "STONE");
            hardness = scalar(unit, call(unit, statements.get(2), BASE, "setHardness", 1), 0);
            float argument = scalar(unit, call(unit, statements.get(3), BASE, "setResistance", 1), 0);
            // Source setHardness establishes a temporary floor. The subsequent setResistance
            // overwrites it, multiplying by 3; the observable explosion resistance divides by 5.
            // Do not fold to * 0.6: that changes the rounding, and intermediate overflow matters.
            resistance = (argument * 3.0f) / 5.0f;
            require(Float.isFinite(resistance), "Nonfinite legacy block resistance");
            var start = unit.span(statements.get(0), "super(Material.ROCK);", "");
            var finish = start;
            for (int i = 1; i < statements.size(); i++) {
                var statement = statements.get(i);
                var next = unit.span(statement, statement.toString(), "");
                require(unit.source().substring(finish.end(), next.start()).isBlank(),
                    "A constructor comment or hidden statement would be lost");
                finish = next;
            }
            String before = unit.source().substring(start.start(), finish.end());
            String indent = unit.source().substring(unit.source().lastIndexOf('\n', start.start() - 1) + 1, start.start());
            String separator = (before.contains("\r\n") ? "\r\n" : "\n") + (indent.isBlank() ? indent : "");
            String after = properties(hardness, resistance) + (column ? separator + SET_X : "");
            edits.add(new Edit(start.start(), finish.end(), start.line(), before, after));
        } else {
            var tool = call(unit, init.getArguments().get(0), PROPERTIES, "setRequiresTool", 0);
            var pair = call(unit, receiver(tool), PROPERTIES, "hardnessAndResistance", 2);
            hardness = scalar(unit, pair, 0);
            resistance = scalar(unit, pair, 1);
            var sound = call(unit, receiver(pair), PROPERTIES, "sound", 1);
            constant(unit, sound.getArguments().get(0), SOUND, "STONE");
            var create = call(unit, receiver(sound), PROPERTIES, "create", 1);
            require(unit.binary(PROPERTIES).equals(unit.element(receiver(create))), "Evaluated properties receiver");
            constant(unit, create.getArguments().get(0), MATERIAL, "ROCK");
            unit.span(statements.get(0), properties(hardness, resistance), "");
            if (column) {
                // The old state container's first axis is X. The modern pillar constructor
                // explicitly selects Y. Legacy metadata zero is Y and is NOT the old default.
                var set = call(unit, statements.get(1), BASE, "setDefaultState", 1);
                var with = call(unit, set.getArguments().get(0), STATE, "with", 2);
                call(unit, receiver(with), BASE, "getDefaultState", 0);
                constant(unit, with.getArguments().get(0), NEW, "AXIS");
                constant(unit, with.getArguments().get(1), AXIS, "X");
                unit.span(statements.get(1), SET_X, "");
            }
        }
        var evidence = List.of("owner:" + owner.getQualifiedName(), "material:ROCK", "tool:required", "sound:STONE",
            "hardness:" + Float.floatToRawIntBits(hardness), "resistance:" + Float.floatToRawIntBits(resistance),
            column ? "axis:X" : "axis:none");
        return new Plan(legacy ? List.copyOf(edits) : List.of(), evidence);
    }

    private static String properties(float hardness, float resistance) {
        return "super(" + PROPERTIES + ".create(Material.ROCK).sound(SoundType.STONE).hardnessAndResistance(" +
            Float.toString(hardness) + "F, " + Float.toString(resistance) + "F).setRequiresTool());";
    }

    private static ExpressionTree receiver(MethodInvocationTree call) {
        require(call.getMethodSelect() instanceof MemberSelectTree, "Expected a qualified native call");
        return ((MemberSelectTree) call.getMethodSelect()).getExpression();
    }

    private static MethodInvocationTree call(Unit unit, Tree tree, String owner, String name, int count) {
        Tree expression = tree instanceof ExpressionStatementTree statement ? statement.getExpression() : tree;
        require(expression instanceof MethodInvocationTree, "Expected native invocation: " + name);
        var call = (MethodInvocationTree) expression;
        var method = (ExecutableElement) unit.element(call);
        require(method.getEnclosingElement().equals(unit.binary(owner)) && method.getSimpleName().contentEquals(name)
            && call.getTypeArguments().isEmpty() && !method.isVarArgs() &&
            method.getParameters().size() == count && call.getArguments().size() == count,
            "Unverified block method or order: " + name);
        if (name.equals("setSoundType") || name.equals("setHardness") || name.equals("setResistance"))
            require(receiver(call) instanceof IdentifierTree id && id.getName().contentEquals("this"),
                "Block setter must target this");
        return call;
    }

    private static void constant(Unit unit, ExpressionTree expression, String owner, String name) {
        require(expression instanceof MemberSelectTree, "Expected a qualified block constant");
        var reference = (MemberSelectTree) expression;
        var symbol = unit.element(reference);
        var type = unit.binary(owner);
        require(unit.element(reference.getExpression()).equals(type) && symbol.getEnclosingElement().equals(type) &&
            symbol.getSimpleName().contentEquals(name) && symbol.getModifiers().containsAll(
                Set.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)), "Wrong native block constant: " + name);
    }

    private static float scalar(Unit unit, MethodInvocationTree call, int index) {
        var formal = ((ExecutableElement) unit.element(call)).getParameters().get(index);
        var argument = call.getArguments().get(index);
        require(formal.asType().getKind() == TypeKind.FLOAT && argument instanceof LiteralTree literal &&
            literal.getValue() instanceof Float value && Float.isFinite(value) && Float.floatToRawIntBits(value) >= 0,
            "Only nonnegative finite direct float literals are supported");
        return (Float) ((LiteralTree) argument).getValue();
    }
}
