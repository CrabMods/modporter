package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreeScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Separate the live value inherited by each wire implementation from any private snapshot.
 * The snapshot, APIs and factory remain source-owned; the compiler symbols, not the names
 * of fields or nested classes, determine the permitted packet and tag operations. */
final class InheritedIntegralFamily {
    private static final Set<TypeKind> NUMBERS = Set.of(TypeKind.BYTE, TypeKind.SHORT, TypeKind.INT);
    private final Unit unit;
    private final TypeElement base;
    private final List<String> proof;
    private final Set<TypeElement> implementations = new LinkedHashSet<>();

    InheritedIntegralFamily(Unit unit, TypeElement base, List<String> proof) {
        this.unit = unit;
        this.base = base;
        this.proof = proof;
    }

    VariableElement inspect(ClassTree declaration) {
        require(base.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.ABSTRACT)),
            "A multi-width family needs a public abstract source owner");
        VariableElement live = null;
        boolean snapshot = false;
        for (var member : declaration.getMembers()) {
            if (member instanceof VariableTree v) {
                var field = (VariableElement) unit.element(v);
                require(field.asType().getKind() == TypeKind.INT && v.getInitializer() == null &&
                    v.getModifiers().getAnnotations().isEmpty(), "Expected uninitialized integer storage");
                if (field.getModifiers().equals(Set.of(Modifier.PROTECTED))) {
                    require(live == null, "Ambiguous inherited storage");
                    live = field;
                } else {
                    require(!snapshot && field.getModifiers().equals(Set.of(Modifier.PRIVATE)),
                        "Only a private, non-inherited snapshot may accompany the shared value");
                    snapshot = true;
                }
                proof.add("storage:" + field.getSimpleName() + ":" + field.getModifiers());
            } else if (member instanceof ClassTree child) {
                var type = (TypeElement) unit.element(child);
                require(type.getKind() == ElementKind.CLASS && type.getNestingKind() == NestingKind.MEMBER &&
                    type.getEnclosingElement().equals(base) && type.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
                    type.getTypeParameters().isEmpty() && type.getInterfaces().isEmpty() &&
                    child.getModifiers().getAnnotations().isEmpty() && same(type.getSuperclass(), base) &&
                    implementations.add(type), "Expected a direct public static implementation of the same owner");
            } else require(member instanceof MethodTree, "Initializers are outside a shared field proof");
        }
        require(live != null && !implementations.isEmpty(), "Missing shared numeric field or codec");
        for (var member : declaration.getMembers()) if (member instanceof MethodTree method) support(method);
        return live;
    }

    private boolean same(TypeMirror type, TypeElement declared) {
        return unit.task().getTypes().isSameType(type, declared.asType());
    }

    private boolean primitive(TypeMirror t) {
        return NUMBERS.contains(t.getKind()) || t.getKind() == TypeKind.BOOLEAN;
    }

    private boolean scalar(TypeMirror t) {
        if (primitive(t) || same(t, unit.binary("java.lang.Integer"))) return true;
        return t instanceof DeclaredType type && type.asElement().equals(unit.binary("java.lang.Enum")) &&
            type.getTypeArguments().size() == 1 && type.getTypeArguments().get(0) instanceof WildcardType w &&
            w.getExtendsBound() == null && w.getSuperBound() == null;
    }

    private void support(MethodTree method) {
        var op = (ExecutableElement) unit.element(method);
        var mods = op.getModifiers();
        boolean constructor = op.getKind() == ElementKind.CONSTRUCTOR;
        boolean factory = same(op.getReturnType(), base);
        require(method.getBody() != null && method.getReceiverParameter() == null && op.getTypeParameters().isEmpty() &&
            op.getThrownTypes().isEmpty() && !op.isVarArgs() &&
            op.getParameters().stream().allMatch(p -> scalar(p.asType())) &&
            method.getModifiers().getAnnotations().stream().allMatch(a ->
                unit.element(a.getAnnotationType()).equals(unit.binary("java.lang.Override"))) &&
            (constructor ? op.getParameters().isEmpty() && mods.equals(Set.of(Modifier.PROTECTED)) :
             factory ? mods.equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) :
                (mods.equals(Set.of(Modifier.PUBLIC)) || mods.equals(Set.of(Modifier.PRIVATE))) &&
                    (op.getReturnType().getKind() == TypeKind.VOID || scalar(op.getReturnType()))),
            "Unverified state operation on the shared field owner");
        proof.add("state:" + op + ":" + op.getReturnType() + ":" + mods);
        new TreeScanner<Void, Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                var target = (ExecutableElement) unit.element(call.getMethodSelect());
                var type = (TypeElement) target.getEnclosingElement();
                var name = target.getSimpleName().toString();
                boolean self = call.getMethodSelect() instanceof IdentifierTree &&
                    (type.equals(base) || same(base.getSuperclass(), type));
                boolean boxed = (type.equals(unit.binary("java.lang.Enum")) && name.equals("ordinal") ||
                    type.equals(unit.binary("java.lang.Integer")) && name.equals("intValue")) &&
                    call.getArguments().isEmpty() && target.getReturnType().getKind() == TypeKind.INT;
                boolean helper = target.getModifiers().contains(Modifier.STATIC) &&
                    call.getMethodSelect() instanceof MemberSelectTree selected &&
                    selected.getExpression() instanceof IdentifierTree && unit.element(selected.getExpression()).equals(type) &&
                    (type.getQualifiedName().contentEquals("com.google.common.base.Preconditions") &&
                        type.equals(unit.binary("com.google.common.base.Preconditions")) && name.equals("checkArgument") ||
                     unit.trees().getPath(type) != null && primitive(target.getReturnType()) &&
                        target.getParameters().stream().allMatch(p -> primitive(p.asType())));
                require((self || boxed || helper) && call.getTypeArguments().isEmpty() && !target.isVarArgs(),
                    "Unverified operation outside the inherited callbacks");
                proof.add("dispatch:" + type + ":" + target);
                return super.visitMethodInvocation(call, unused);
            }

            @Override public Void visitNewClass(NewClassTree node, Void unused) {
                var target = (ExecutableElement) unit.element(node);
                var type = target.getEnclosingElement();
                require(factory && node.getEnclosingExpression() == null && node.getClassBody() == null &&
                    node.getTypeArguments().isEmpty() && node.getIdentifier() instanceof IdentifierTree &&
                    (implementations.contains(type) && node.getArguments().isEmpty() ||
                        type.equals(unit.binary("java.lang.IllegalArgumentException")) && node.getArguments().size() == 1 &&
                        node.getArguments().get(0) instanceof LiteralTree literal && literal.getValue() instanceof String),
                    "A factory may select only a direct sibling codec or throw a literal argument error");
                proof.add("allocate:" + type + ":" + target);
                return super.visitNewClass(node, unused);
            }

            @Override public Void visitVariable(VariableTree node, Void unused) {
                var symbol = unit.element(node);
                require(symbol.getKind() == ElementKind.LOCAL_VARIABLE && primitive(symbol.asType()),
                    "Expected a primitive local in non-codec support code");
                return super.visitVariable(node, unused);
            }

            @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                check(unit.element(node));
                return super.visitIdentifier(node, unused);
            }

            @Override public Void visitMemberSelect(MemberSelectTree node, Void unused) {
                check(unit.element(node));
                return super.visitMemberSelect(node, unused);
            }

            private void check(Element symbol) {
                if (symbol instanceof TypeElement t) {
                    require(t.equals(base) || implementations.contains(t) || unit.trees().getPath(t) != null ||
                        Set.of("java.lang.Byte", "java.lang.Short", "java.lang.Integer", "java.lang.IllegalArgumentException",
                            "com.google.common.base.Preconditions").contains(t.getQualifiedName().toString()),
                        "Unverified type in shared-field support code");
                } else if (symbol.getKind().isField()) {
                    require(symbol.getSimpleName().contentEquals("this") && symbol.getEnclosingElement().equals(base) ||
                        primitive(symbol.asType()) && (symbol.getEnclosingElement().equals(base) ||
                            symbol.getEnclosingElement() instanceof TypeElement t && same(base.getSuperclass(), t) ||
                            symbol instanceof VariableElement constant && constant.getConstantValue() != null),
                        "A state operation escaped the primitive owner");
                }
            }

            @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void unused) {
                throw new IllegalArgumentException("No deferred callbacks in inherited field access");
            }
            @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                throw new IllegalArgumentException("No member references in inherited field access");
            }
            @Override public Void visitClass(ClassTree node, Void unused) {
                throw new IllegalArgumentException("No local types in shared state support code");
            }
        }.scan(method.getBody(), null);
    }
}
