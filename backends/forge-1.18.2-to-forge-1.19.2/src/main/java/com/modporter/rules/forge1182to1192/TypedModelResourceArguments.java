package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;

/** An independent, closed model-provider compiler profile. Never match a fluent method by name alone. */
final class TypedModelResourceArguments {
    private static final String RESOURCE = "net.minecraft.resources.ResourceLocation";
    private static final String MODELS = "net.minecraftforge.client.model.generators.";

    private static String name(Element element) {
        return element instanceof TypeElement type ? type.getQualifiedName().toString() : "";
    }
    private static boolean is(TypeMirror type, String expected) {
        return type instanceof DeclaredType d && name(d.asElement()).equals(expected);
    }
    private static String provider(HistoricJavaAttribution.Unit u, TreePath path) {
        for (TreePath p = path.getParentPath(); p != null; p = p.getParentPath()) {
            if (p.getLeaf() instanceof LambdaExpressionTree || p.getLeaf() instanceof ClassTree) break;
            if (!(p.getLeaf() instanceof MethodTree)) continue;
            if (!(u.trees().getElement(p) instanceof ExecutableElement method) ||
                !(method.getEnclosingElement() instanceof TypeElement type) ||
                type.getNestingKind() != NestingKind.TOP_LEVEL || !method.getParameters().isEmpty()) break;
            String base = switch (method.getSimpleName().toString()) {
                case "registerModels" -> "ModelProvider";
                case "registerStatesAndModels" -> "BlockStateProvider";
                default -> "";
            };
            if (base.isEmpty()) break;
            TypeElement role = u.elements().getTypeElement(MODELS + base);
            if (role == null || u.trees().getPath(role) != null) break;
            for (var member : role.getEnclosedElements()) {
                if (member instanceof ExecutableElement m && m.getKind() == ElementKind.METHOD &&
                    u.elements().overrides(method, m, type)) return name(type) + "#" + method.getSimpleName();
            }
            break;
        }
        throw new IllegalArgumentException("Unproven Forge model provider callback");
    }

    static TypedStaticResourceKey.Plan inspect(List<HistoricJavaAttribution.Unit> units) {
        var bindings = new ArrayList<TypedStaticResourceKey.Binding>();
        var edits = new ArrayList<TypedStaticResourceKey.Edit>();
        // Preserve the single allocation of a shared static parent/texture key. Never inline it
        // at the use site or discard the evaluation of an expression-qualified static access.
        Set<Tree> accounted = Collections.newSetFromMap(new IdentityHashMap<>());
        var fields = TypedStaticResourceKey.inspect(units, accounted, true);
        var keys = new HashMap<String, TypedStaticResourceKey.Binding>();
        for (var entry : fields.bindings()) keys.put(entry.field(), entry);
        var used = new HashSet<String>();
        for (var u : units) {
            new TreePathScanner<Void,Void>() {
                int position;
                @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                    var here = getCurrentPath();
                    if (call.getArguments().size() == 2 &&
                        u.trees().getElement(here) instanceof ExecutableElement method &&
                        method.getKind() == ElementKind.METHOD && method.getModifiers().contains(Modifier.PUBLIC) &&
                        !method.getModifiers().contains(Modifier.STATIC) && method.getParameters().size() == 2 &&
                        is(method.getParameters().get(0).asType(), "java.lang.String") &&
                        is(method.getParameters().get(1).asType(), RESOURCE) &&
                        u.trees().getPath(method.getEnclosingElement()) == null) {
                        String role = name(method.getEnclosingElement()) + "#" + method.getSimpleName();
                        if (role.equals(MODELS + "ModelProvider#withExistingParent") ||
                            role.equals(MODELS + "ModelBuilder#texture")) {
                            var value = call.getArguments().get(1);
                            var arg = call.getArguments().get(0);
                            if (!(arg instanceof LiteralTree literal && literal.getValue() instanceof String label) ||
                                !call.getTypeArguments().isEmpty())
                                throw new IllegalArgumentException("Model slot must be a direct literal");
                            String key = provider(u, here) + "/" + position++ + "/" + role + "/" +
                                u.trees().getTypeMirror(here) + "/" + label;
                            var edit = TypedStaticResourceKey.readExpression(u, value, key);
                            if (edit != null && accounted.add(value)) {
                                bindings.add(edit.binding());
                                if (!edit.replacement().isEmpty()) edits.add(edit);
                            } else {
                                var at = new TreePath(here, value);
                                if (!(u.trees().getElement(at) instanceof VariableElement field) ||
                                    field.getKind() != ElementKind.FIELD || u.trees().getPath(field) == null ||
                                    !(value instanceof IdentifierTree || value instanceof MemberSelectTree select &&
                                        field.getEnclosingElement().equals(u.trees().getElement(
                                            new TreePath(at, select.getExpression())))))
                                    throw new IllegalArgumentException("Unproven model key expression or qualifier");
                                String owner = name(field.getEnclosingElement()) + "#" + field.getSimpleName();
                                var binding = keys.get(owner);
                                if (binding == null) throw new IllegalArgumentException("Model key must have a closed initializer");
                                used.add(owner);
                                bindings.add(new TypedStaticResourceKey.Binding(u.relativePath(), key, binding.id(), owner));
                            }
                        }
                    }
                    return super.visitMethodInvocation(call, unused);
                }
                @Override public Void visitNewClass(NewClassTree create, Void unused) {
                    var id = new TreePath(getCurrentPath(), create.getIdentifier());
                    if (!accounted.contains(create) && is(u.trees().getTypeMirror(id), RESOURCE))
                        throw new IllegalArgumentException("Unaccounted resource constructor in model graph");
                    return super.visitNewClass(create, unused);
                }
            }.scan(u.tree(), null);
        }
        if (!keys.keySet().equals(used))
            throw new IllegalArgumentException("Static resource key outside the model argument graph");
        bindings.addAll(fields.bindings());
        edits.addAll(fields.edits());
        bindings.sort(Comparator.comparing(TypedStaticResourceKey.Binding::field));
        return new TypedStaticResourceKey.Plan(List.copyOf(bindings), List.copyOf(edits));
    }
}
