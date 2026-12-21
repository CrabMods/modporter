package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/**
 * Preserve a stateless listener adapter. The only call crosses into an unchanged
 * independent source owner at an Iterable<?> boundary, not an inferred overload.
 */
final class ObserverForwarder {
    private ObserverForwarder() {}

    static Map<TypeElement, TypeElement> inspect(Map<TypeElement, Unit> units, Map<TypeElement, Path> files,
        Set<Path> selected, Map<TypeElement, ExecutableElement> observers, Map<TypeElement, Plan> plans) {
        var accepted = new LinkedHashMap<TypeElement, TypeElement>();
        if (observers.isEmpty()) return accepted;
        for (var owner : units.keySet()) {
            for (var parent : owner.getInterfaces()) {
                var listener = (TypeElement) ((DeclaredType) parent).asElement();
                var hook = observers.get(listener);
                if (hook == null) continue;
                var u = units.get(owner);
                require(!plans.containsKey(owner) && !selected.contains(files.get(owner)) &&
                    owner.getKind() == ElementKind.CLASS && owner.getInterfaces().size() == 1 &&
                    owner.getTypeParameters().isEmpty() && owner.getAnnotationMirrors().isEmpty() &&
                    (owner.getModifiers().equals(Set.of(Modifier.PUBLIC)) ||
                        owner.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.FINAL))),
                    "A change-set forwarder must implement its sole direct source listener");
                var base = (TypeElement) ((DeclaredType) owner.getSuperclass()).asElement();
                require(units.containsKey(base) && units.get(base).source().length() <= 65536 && !selected.contains(files.get(base)) && !plans.containsKey(base) &&
                    base.getKind() == ElementKind.CLASS && base.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
                    base.getInterfaces().isEmpty() && base.getTypeParameters().isEmpty() &&
                    base.getAnnotationMirrors().isEmpty() && units.get(base).declarations().getTypeDecls().size() == 1 &&
                    u.task().getTypes().isSameType(base.getSuperclass(), u.binary("java.lang.Object").asType()),
                    "The receiving type must be an independent, concrete source owner");
                var data = (TypeElement) ((DeclaredType) ((DeclaredType) hook.getParameters().get(0).asType())
                    .getTypeArguments().get(0)).asElement();
                var allowed = Set.of(listener, data, base, u.binary("java.util.Set"));
                for (var line : u.declarations().getImports()) require(!line.isStatic() &&
                    allowed.contains(u.element(line.getQualifiedIdentifier())), "Unexpected forwarder import");

                var method = body(u, owner, hook);
                var operation = target(u, method, base);
                // The downstream algorithm is not rewritten. It remains outside the selected
                // graph, so the ordinary consumer escape check still scans its entire body.
                var evidence = List.of("observer:" + owner + ":" + listener + "." + hook.getSimpleName() +
                    ":same-set:" + data + ":to:" + base + "." + operation.getSimpleName() + "(Iterable<?>)",
                    units.get(base).source());
                plans.put(owner, new Plan(List.of(), evidence));
                accepted.put(owner, listener);
            }
        }
        return accepted;
    }

    private static MethodTree body(Unit u, TypeElement owner, ExecutableElement hook) {
        require(u.declarations().getTypeDecls().size() == 1, "A forwarder must be the sole top-level class");
        var type = (ClassTree) u.declarations().getTypeDecls().get(0);
        MethodTree result = null;
        for (var member : type.getMembers()) {
            require(member instanceof MethodTree, "A forwarder cannot add state, initializers or nested types");
            var method = (MethodTree) member;
            var op = (ExecutableElement) u.element(method);
            if (op.getKind() == ElementKind.CONSTRUCTOR) {
                require(u.trees().getSourcePositions().getEndPosition(u.declarations(), method) < 0,
                    "Explicit forwarder construction is outside this proof");
                continue;
            }
            var annotations = method.getModifiers().getAnnotations();
            require(result == null && op.getModifiers().equals(Set.of(Modifier.PUBLIC)) && annotations.size() == 1 &&
                u.element(annotations.get(0).getAnnotationType()).equals(u.binary("java.lang.Override")) &&
                op.getTypeParameters().isEmpty() && !op.isVarArgs() && op.getThrownTypes().isEmpty() &&
                method.getReceiverParameter() == null && op.getParameters().size() == 1 &&
                method.getParameters().get(0).getModifiers().getAnnotations().isEmpty() &&
                u.task().getElements().overrides(op, hook, owner) &&
                u.task().getTypes().isSameType(op.asType(), hook.asType()) && method.getBody() != null &&
                method.getBody().getStatements().size() == 1,
                "An observer may only implement the exact declared listener");
            result = method;
        }
        return Objects.requireNonNull(result, "Missing forwarder");
    }

    private static ExecutableElement target(Unit u, MethodTree method, TypeElement base) {
        var step = method.getBody().getStatements().get(0);
        require(step instanceof ExpressionStatementTree expression &&
            expression.getExpression() instanceof MethodInvocationTree, "Require a direct handoff");
        var call = (MethodInvocationTree) ((ExpressionStatementTree) step).getExpression();
        var arg = u.element(method.getParameters().get(0));
        require(call.getMethodSelect() instanceof IdentifierTree && call.getArguments().size() == 1 &&
            call.getArguments().get(0) instanceof IdentifierTree &&
            arg.equals(u.element(call.getArguments().get(0))) && call.getTypeArguments().isEmpty(),
            "Preserve one exact set, the current receiver and unconditional dispatch");
        var op = (ExecutableElement) u.element(call);
        var params = op.getParameters();
        require(op.getEnclosingElement().equals(base) && op.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
            op.getTypeParameters().isEmpty() && op.getReturnType().getKind() == TypeKind.VOID &&
            op.getThrownTypes().isEmpty() && !op.isVarArgs() && params.size() == 1 &&
            params.get(0).asType() instanceof DeclaredType sequence &&
            sequence.asElement().equals(u.binary("java.lang.Iterable")) &&
            sequence.getTypeArguments().size() == 1 &&
            sequence.getTypeArguments().get(0) instanceof javax.lang.model.type.WildcardType any &&
            any.getExtendsBound() == null && any.getSuperBound() == null,
            "The declared source sink must consume Iterable<?> without narrowing");
        return op;
    }
}
