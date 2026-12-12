package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** A finite conversion from native directions into a separately owned enum. Names are not ordinals. */
final class EnumDirectionAttribution {
    private static final String OLD = "net.minecraft.util.EnumFacing";
    private static final String NEXT = "net.minecraft.util.Direction";
    private static final List<String> DOMAIN = List.of("DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST");

    private EnumDirectionAttribution() {}

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources,
                                   Set<Path> selected, boolean legacy) throws IOException {
        return session.compile(binaries, sources, selected, legacy, EnumDirectionAttribution::verify);
    }

    private static Plan verify(Unit unit, boolean legacy) {
        var syntax = unit.declarations();
        var node = (ClassTree) syntax.getTypeDecls().get(0);
        var local = (TypeElement) unit.element(node);
        var face = unit.binary(legacy ? OLD : NEXT);
        var names = face.getEnclosedElements().stream().filter(e -> e.getKind() == ElementKind.ENUM_CONSTANT)
            .map(e -> e.getSimpleName().toString()).toList();
        require(face.getKind() == ElementKind.ENUM && names.equals(DOMAIN) && node.getKind() == Tree.Kind.ENUM &&
            node.getImplementsClause().isEmpty() && node.getModifiers().getAnnotations().isEmpty(),
            "A complete six-direction domain and a separately owned enum are required");
        require(syntax.getImports().size() == 1 && !syntax.getImports().get(0).isStatic(),
            "Only the explicit direction import is supported");
        var id = syntax.getImports().get(0).getQualifiedIdentifier();
        require(face.equals(unit.element(id)), "Foreign direction import");
        var edits = new ArrayList<Edit>();
        edits.add(unit.span(id, legacy ? OLD : NEXT, NEXT));
        var proof = new ArrayList<String>();
        proof.add("owner:" + local.getQualifiedName());
        int nativeMaps = 0, constants = 0;
        for (var member : node.getMembers()) {
            var binding = unit.element(member);
            if (binding.getKind() == ElementKind.ENUM_CONSTANT) {
                require(member instanceof VariableTree value && value.getModifiers().getAnnotations().isEmpty() &&
                    value.getInitializer() instanceof NewClassTree creation && creation.getClassBody() == null &&
                    creation.getArguments().isEmpty(), "Only plain local enum values are supported");
                constants++;
                proof.add("local:" + binding.getSimpleName());
                continue;
            }
            if (binding.getKind() == ElementKind.CONSTRUCTOR) {
                require(unit.trees().getSourcePositions().getEndPosition(syntax, member) < 0,
                    "Authored enum initialization is outside the switch proof");
                continue;
            }
            require(member instanceof MethodTree, "Mutable tables or other enum members require a separate proof");
            var method = (MethodTree) member;
            var op = (ExecutableElement) binding;
            boolean fromNative = op.getModifiers().contains(Modifier.STATIC);
            var types = unit.task().getTypes();
            require(op.getModifiers().contains(Modifier.PUBLIC) && !op.isVarArgs() && op.getTypeParameters().isEmpty() &&
                !op.getModifiers().contains(Modifier.SYNCHRONIZED) && method.getThrows().isEmpty() &&
                method.getModifiers().getAnnotations().isEmpty() && method.getReceiverParameter() == null &&
                types.isSameType(op.getReturnType(), local.asType()) && method.getBody() != null &&
                method.getBody().getStatements().size() == 1 &&
                method.getBody().getStatements().get(0) instanceof SwitchTree,
                "Expected one pure direction switch returning the local enum");
            var dispatch = (SwitchTree) method.getBody().getStatements().get(0);
            ExpressionTree selector = dispatch.getExpression();
            while (selector instanceof ParenthesizedTree parens) selector = parens.getExpression();
            require(selector instanceof IdentifierTree, "A switch selector cannot evaluate a callback or an ordinal");
            if (fromNative) {
                require(op.getParameters().size() == 1 && op.getParameters().get(0).equals(unit.element(selector)) &&
                    types.isSameType(op.getParameters().get(0).asType(), face.asType()) &&
                    method.getParameters().get(0).getModifiers().getAnnotations().isEmpty(),
                    "The selector must be the exact native direction parameter");
                var type = method.getParameters().get(0).getType();
                require(type instanceof IdentifierTree && unit.element(type).equals(face), "Missing simple direction type");
                edits.add(unit.span(type, legacy ? "EnumFacing" : "Direction", "Direction"));
                nativeMaps++;
            } else {
                require(op.getParameters().isEmpty() && ((IdentifierTree) selector).getName().contentEquals("this") &&
                    types.isSameType(unit.element(selector).asType(), local.asType()),
                    "A local enum map must dispatch directly on this");
            }
            proof.add("method:" + op.getSimpleName() + ":" + (fromNative ? "native" : "local"));
            var cases = new LinkedHashMap<String, String>();
            var source = fromNative ? face : local;
            for (var branch : dispatch.getCases()) {
                var labels = branch.getExpressions();
                var statements = branch.getStatements();
                require(branch.getCaseKind() == CaseTree.CaseKind.STATEMENT && labels.size() <= 1 &&
                    statements != null && statements.size() == 1 && statements.get(0) instanceof ReturnTree,
                    "The original switch must have a single return per case without fall-through");
                String key = labels.isEmpty() ? "default" : constant(unit, labels.get(0), source);
                var output = ((ReturnTree) statements.get(0)).getExpression();
                String value = output.getKind() == Tree.Kind.NULL_LITERAL ? "null" : constant(unit, output, local);
                require(cases.put(key, value) == null, "Ambiguous or duplicate switch label");
            }
            require(cases.containsKey("default") && cases.size() >= 2,
                "Every finite map requires an explicit fallback and a concrete case");
            for (var field : source.getEnclosedElements()) {
                if (field.getKind() != ElementKind.ENUM_CONSTANT) continue;
                var name = field.getSimpleName().toString();
                proof.add("map:" + name + ":" + cases.getOrDefault(name, cases.get("default")));
            }
            proof.add("default:" + cases.get("default"));
            proof.add("null:switch");
        }
        require(constants > 0 && nativeMaps > 0, "No direction map with local values");
        return new Plan(legacy ? List.copyOf(edits) : List.of(), List.copyOf(proof));
    }

    private static String constant(Unit unit, ExpressionTree expression, TypeElement owner) {
        require(expression instanceof IdentifierTree ||
            expression instanceof MemberSelectTree field && owner.equals(unit.element(field.getExpression())),
            "A direction arm may only return a literal local enum constant or null");
        var field = unit.element(expression);
        require(field.getKind() == ElementKind.ENUM_CONSTANT && owner.equals(field.getEnclosingElement()),
            "Unexpected enum constant owner");
        return field.getSimpleName().toString();
    }
}
