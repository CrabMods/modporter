package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** A default key factory and identity-copy contract, not a packet or registry rewrite. */
final class IdentitySerializerAttribution {
    private static final String PREFIX = "net.minecraft.network.datasync.";
    private static final String OLD = PREFIX + "DataSerializer";
    private static final String NEXT = PREFIX + "IDataSerializer";
    private static final String KEY = PREFIX + "DataParameter";

    private IdentitySerializerAttribution() {}

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> source,
                                   Set<Path> selected, boolean legacy) throws IOException {
        return session.compile(binaries, source, selected, legacy, IdentitySerializerAttribution::verify);
    }

    private static Plan verify(Unit unit, boolean legacy) {
        var declarations = unit.declarations();
        var node = (ClassTree) declarations.getTypeDecls().get(0);
        var owner = (TypeElement) unit.element(node);
        var type = unit.binary(legacy ? OLD : NEXT);
        var parameter = unit.binary(KEY);
        var override = unit.binary("java.lang.Override");
        require(node.getKind() == Tree.Kind.INTERFACE && node.getModifiers().getAnnotations().isEmpty() &&
            node.getTypeParameters().size() == 1 && node.getTypeParameters().get(0).getBounds().isEmpty() &&
            node.getTypeParameters().get(0).getAnnotations().isEmpty() &&
            node.getImplementsClause().size() == 1 && node.getMembers().size() == 2,
            "Only one-parameter interfaces declaring precisely the verified defaults are supported");
        var variable = owner.getTypeParameters().get(0).asType();
        var types = unit.task().getTypes();
        var expectedParent = types.getDeclaredType(type, variable);
        var expectedParameter = types.getDeclaredType(parameter, variable);
        require(owner.getInterfaces().size() == 1 && types.isSameType(owner.getInterfaces().get(0), expectedParent),
            "Unbound generic serializer parent");
        var edits = new ArrayList<Edit>();
        var imports = new HashSet<Element>();
        for (var entry : declarations.getImports()) {
            var id = entry.getQualifiedIdentifier();
            require(!entry.isStatic() && !id.toString().endsWith(".*"), "Only explicit serializer imports are allowed");
            var symbol = unit.element(id);
            require(imports.add(symbol) && (type.equals(symbol) || parameter.equals(symbol)),
                "Unexpected serializer dependency");
            if (type.equals(symbol)) edits.add(unit.span(id, legacy ? OLD : NEXT, NEXT));
        }
        require(imports.size() == 2, "Missing serializer or key import");
        var parent = node.getImplementsClause().get(0);
        require(parent instanceof ParameterizedTypeTree parentType &&
            parentType.getType() instanceof IdentifierTree && unit.element(parentType.getType()).equals(type),
            "Unverified inherited native owner");
        edits.add(unit.span(((ParameterizedTypeTree) parent).getType(),
            legacy ? "DataSerializer" : "IDataSerializer", "IDataSerializer"));
        var roles = new ArrayList<String>();
        roles.add("owner:" + owner.getQualifiedName());
        for (var member : node.getMembers()) {
            require(member instanceof MethodTree, "Unknown serializer member");
            var method = (MethodTree) member;
            var symbol = (ExecutableElement) unit.element(method);
            var annotations = method.getModifiers().getAnnotations();
            require(symbol.isDefault() && !symbol.isVarArgs() && symbol.getTypeParameters().isEmpty() &&
                symbol.getParameters().size() == 1 && symbol.getParameters().get(0).getAnnotationMirrors().isEmpty() &&
                method.getReceiverParameter() == null && method.getThrows().isEmpty() &&
                method.getBody() != null && method.getBody().getStatements().size() == 1 &&
                method.getBody().getStatements().get(0) instanceof ReturnTree &&
                annotations.size() == 1 && override.equals(unit.element(annotations.get(0).getAnnotationType())),
                "Only native overrides with a single direct return are supported");
            var matches = type.getEnclosedElements().stream()
                .filter(e -> e instanceof ExecutableElement).map(e -> (ExecutableElement) e)
                .filter(candidate -> unit.task().getElements().overrides(symbol, candidate, owner)).toList();
            require(matches.size() == 1, "No unique native override");
            var argument = symbol.getParameters().get(0);
            var result = ((ReturnTree) method.getBody().getStatements().get(0)).getExpression();
            if (symbol.getSimpleName().contentEquals("copyValue")) {
                require(types.isSameType(argument.asType(), variable) && types.isSameType(symbol.getReturnType(), variable)
                    && result instanceof IdentifierTree && argument.equals(unit.element(result)),
                    "A serializer copy must return its exact argument including null");
                roles.add("copy:identity");
            } else {
                require(symbol.getSimpleName().contentEquals("createKey") &&
                    matches.get(0).isDefault() != legacy && argument.asType().getKind() == TypeKind.INT &&
                    types.isSameType(symbol.getReturnType(), expectedParameter) &&
                    result instanceof NewClassTree key && key.getClassBody() == null &&
                    key.getEnclosingExpression() == null && key.getArguments().size() == 2 &&
                    key.getTypeArguments().isEmpty() && key.getIdentifier() instanceof ParameterizedTypeTree,
                    "A key must be created directly against this serializer");
                var key = (NewClassTree) result;
                var constructor = (ExecutableElement) unit.element(key);
                var inputs = constructor.getParameters();
                var args = key.getArguments();
                var constructed = unit.trees().getTypeMirror(
                    com.sun.source.util.TreePath.getPath(declarations, result));
                require(parameter.equals(constructor.getEnclosingElement()) &&
                    types.isSameType(constructed, expectedParameter) &&
                    constructor.getModifiers().contains(Modifier.PUBLIC) && inputs.size() == 2 &&
                    inputs.get(0).asType().getKind() == TypeKind.INT &&
                    types.isSameType(inputs.get(1).asType(),
                        types.getDeclaredType(type, parameter.getTypeParameters().get(0).asType())) &&
                    args.get(0) instanceof IdentifierTree && argument.equals(unit.element(args.get(0))) &&
                    args.get(1) instanceof IdentifierTree self && self.getName().contentEquals("this") &&
                    types.isSameType(unit.element(self).asType(), owner.asType()),
                    "The key must use the original int ID and the same serializer instance");
                roles.add("key:new:int:this");
            }
        }
        require(roles.contains("copy:identity") && roles.contains("key:new:int:this"),
            "Missing matching identity copy or key constructor");
        return new Plan(legacy ? List.copyOf(edits) : List.of(), List.copyOf(roles));
    }
}
