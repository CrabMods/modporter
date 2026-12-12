package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;

/** Direct reads and aliases of the shared ordinal table. No values() clone or remainder indexing. */
final class StockDirectionTableAttribution {
    private static final String OLD = "net.minecraft.util.EnumFacing";
    private static final String NEW = "net.minecraft.util.Direction";
    private final JavacTask task;
    private final Trees trees;
    private final CompilationUnitTree unit;
    private final TypeElement face;
    private final String source;
    private final boolean legacy;
    private final List<StockGeometryAttribution.Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private TypeElement child;
    private int reads;
    private int factories;

    private StockDirectionTableAttribution(JavacTask task, Trees trees, CompilationUnitTree unit, TypeElement face,
                                           String source, boolean legacy) {
        this.task = task;
        this.trees = trees;
        this.unit = unit;
        this.face = face;
        this.source = source;
        this.legacy = legacy;
    }

    static StockGeometryAttribution.Plan inspect(JavacTask task, Trees trees, CompilationUnitTree unit,
                                                 String source, boolean legacy) {
        TypeElement face = task.getElements().getTypeElement(legacy ? OLD : NEW);
        return new StockDirectionTableAttribution(task, trees, unit, face, source, legacy).verify();
    }

    private StockGeometryAttribution.Plan verify() {
        require(unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
            "A table holder must be one complete class");
        ClassTree top = (ClassTree) unit.getTypeDecls().get(0);
        require(top.getKind() == Tree.Kind.CLASS && top.getExtendsClause() == null && top.getImplementsClause().isEmpty()
            && top.getTypeParameters().isEmpty() && top.getModifiers().getAnnotations().isEmpty(),
            "Cannot change an inherited direction table contract");
        int imports = 0;
        for (var imp : unit.getImports()) {
            var id = imp.getQualifiedIdentifier();
            require(!imp.isStatic() && !id.toString().endsWith(".*"), "Require explicit table imports");
            if (face.equals(element(id))) {
                change(id, OLD, NEW);
                imports++;
            }
        }
        require(imports == 1, "Table access requires one direct native import");
        for (var member : top.getMembers()) {
            if (member instanceof ClassTree nested) checkConverter(nested);
        }
        for (var member : top.getMembers()) {
            if (member instanceof VariableTree field) checkField(field);
            else if (member instanceof MethodTree method) checkMethod(method, false);
            else require(member instanceof ClassTree, "Unattributed direction table initializer");
        }
        require(reads > 0 && (child == null || factories > 0), "No shared table access or unbound iterator factory");
        edits.sort(Comparator.comparingInt(StockGeometryAttribution.Edit::start));
        return new StockGeometryAttribution.Plan(List.copyOf(edits), List.copyOf(evidence));
    }

    private void checkConverter(ClassTree nested) {
        require(child == null && nested.getKind() == Tree.Kind.CLASS && nested.getTypeParameters().isEmpty()
            && nested.getModifiers().getFlags().containsAll(Set.of(Modifier.PRIVATE, Modifier.STATIC))
            && nested.getExtendsClause() instanceof ParameterizedTypeTree && nested.getImplementsClause().isEmpty()
            && nested.getModifiers().getAnnotations().isEmpty(), "Expected one private static iterator converter");
        child = (TypeElement) element(nested);
        var parent = (ParameterizedTypeTree) nested.getExtendsClause();
        var base = (TypeElement) element(parent.getType());
        var iterator = task.getElements().getTypeElement("java.util.Iterator");
        require(trees.getPath(base) != null && base.getTypeParameters().size() == 1 &&
            task.getTypes().isSubtype(task.getTypes().erasure(child.asType()), task.getTypes().erasure(iterator.asType())),
            "Iterator converter must extend an attributed source declaration");
        argument(parent);
        evidence.add("iterator:" + base.getQualifiedName() + ":" + child.getQualifiedName());
        require(nested.getMembers().size() == 2, "Unexpected iterator converter member");
        for (var member : nested.getMembers()) {
            require(member instanceof MethodTree, "Expected a single iterator constructor and callback");
            checkMethod((MethodTree) member, true);
        }
    }

    private void checkField(VariableTree field) {
        require(field.getModifiers().getFlags().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL)) &&
            field.getModifiers().getAnnotations().isEmpty() && field.getType() instanceof ArrayTypeTree,
            "Only static final direction array bindings are supported");
        token(((ArrayTypeTree) field.getType()).getType());
        evidence.add("binding:" + field.getName());
        if (field.getInitializer() instanceof NewArrayTree array) {
            require(array.getType() == null && array.getInitializers() != null, "Expected direct array literals");
            for (var entry : array.getInitializers()) {
                require(entry instanceof MemberSelectTree && element(entry).getKind() == ElementKind.ENUM_CONSTANT &&
                    face.equals(element(entry).getEnclosingElement()), "Unbound direction constant");
                token(((MemberSelectTree) entry).getExpression());
                evidence.add("constant:" + element(entry).getSimpleName());
            }
        } else {
            shared(field.getInitializer());
        }
    }

    private void checkMethod(MethodTree method, boolean nested) {
        var binding = (ExecutableElement) element(method);
        require(method.getBody() != null && method.getBody().getStatements().size() == 1 &&
            method.getTypeParameters().isEmpty() && method.getReceiverParameter() == null &&
            method.getThrows().isEmpty(), "Unexpected work in a direction table method");
        var action = method.getBody().getStatements().get(0);
        var parameters = binding.getParameters();
        boolean singleInt = parameters.size() == 1 && parameters.get(0).asType().getKind() == TypeKind.INT;
        if (method.getReturnType() == null) {
            require(action instanceof ExpressionStatementTree line &&
                line.getExpression() instanceof MethodInvocationTree call && call.getMethodSelect().toString().equals("super")
                && (nested ? singleInt && call.getArguments().size() == 1 &&
                    sameParameter(call.getArguments().get(0), parameters.get(0)) :
                    parameters.isEmpty() && call.getArguments().isEmpty()), "A table owner constructor cannot change its input");
            return;
        }
        require(singleInt && action instanceof ReturnTree, "A direction table reader takes one integer");
        var value = ((ReturnTree) action).getExpression();
        var result = method.getReturnType();
        if (result instanceof ParameterizedTypeTree generic) {
            require(!nested && child != null && binding.getModifiers().contains(Modifier.STATIC) &&
                element(generic.getType()).equals(task.getElements().getTypeElement("java.util.Iterator")) &&
                value instanceof NewClassTree create && create.getClassBody() == null &&
                element(create).getEnclosingElement().equals(child) && create.getArguments().size() == 1 &&
                masked(create.getArguments().get(0), parameters.get(0)), "Unattributed direction iterator factory");
            argument(generic);
            evidence.add("factory:" + binding.getSimpleName() + ":" + value);
            factories++;
            return;
        }
        token(result);
        require(value instanceof ArrayAccessTree read && sameParameter(read.getIndex(), parameters.get(0)),
            "A direction reader must index the original integer directly");
        if (nested) {
            var base = (TypeElement) task.getTypes().asElement(child.getSuperclass());
            var callback = base.getEnclosedElements().stream()
                .filter(e -> e instanceof ExecutableElement).map(e -> (ExecutableElement) e)
                .filter(candidate -> candidate.getModifiers().contains(Modifier.ABSTRACT) &&
                    task.getTypes().isSameType(candidate.getReturnType(), base.getTypeParameters().get(0).asType()) &&
                    task.getElements().overrides(binding, candidate, child))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("No matching generic iterator callback"));
            verifyCursor(base, callback);
        } else {
            require(binding.getModifiers().contains(Modifier.STATIC), "Direction reader must be static");
        }
        evidence.add("index:" + binding.getSimpleName() + ":" + nested);
        shared(((ArrayAccessTree) value).getExpression());
    }

    // An erased T is not automatically safe. Its source owner could inspect the result,
    // save it, or expose other callbacks before returning from Iterator.next().
    private void verifyCursor(TypeElement base, ExecutableElement callback) {
        var type = base.getTypeParameters().get(0).asType();
        var parent = (DeclaredType) base.getSuperclass();
        var iterator = task.getElements().getTypeElement("java.util.Iterator");
        String parentName = ((TypeElement) parent.asElement()).getQualifiedName().toString();
        DeclaredType delegate;
        if (parentName.equals("java.lang.Object") && base.getInterfaces().size() == 1) {
            delegate = (DeclaredType) base.getInterfaces().get(0);
            require(delegate.asElement().equals(iterator), "Different iterator superinterface");
        } else {
            require(base.getInterfaces().isEmpty() &&
                parentName.equals("com.google.common.collect.UnmodifiableIterator") &&
                trees.getPath(parent.asElement()) == null, "Unverified iterator superclass");
            delegate = parent;
        }
        require(delegate.getTypeArguments().size() == 1 &&
            task.getTypes().isSameType(delegate.getTypeArguments().get(0), type),
            "The same generic parameter must cross the iterator boundary");
        var sourcePath = trees.getPath(base);
        var declaration = (ClassTree) sourcePath.getLeaf();
        int[] returns = {0};
        for (var part : declaration.getMembers()) {
            var location = new TreePath(sourcePath, part);
            var symbol = trees.getElement(location);
            if (part instanceof VariableTree field) {
                require(symbol.asType().getKind() == TypeKind.INT && field.getInitializer() == null &&
                    !symbol.getModifiers().contains(Modifier.STATIC), "Unsupported iterator state");
                continue;
            }
            require(part instanceof MethodTree, "Unsupported iterator declaration");
            var method = (ExecutableElement) symbol;
            if (method.equals(callback)) continue;
            var name = method.getSimpleName().toString();
            boolean next = name.equals("next") && method.getParameters().isEmpty() &&
                task.getTypes().isSameType(method.getReturnType(), type);
            boolean test = name.equals("hasNext") && method.getParameters().isEmpty() &&
                method.getReturnType().getKind() == TypeKind.BOOLEAN;
            boolean init = method.getKind() == ElementKind.CONSTRUCTOR && method.getParameters().size() == 1 &&
                method.getParameters().get(0).asType().getKind() == TypeKind.INT;
            require((next || test || init) && ((MethodTree) part).getBody() != null,
                "Unknown iterator observer");
            new TreePathScanner<Void,Void>() {
                @Override public Void visitReturn(ReturnTree statement, Void unused) {
                    if (next) {
                        require(statement.getExpression() instanceof MethodInvocationTree &&
                            callback.equals(trees.getElement(new TreePath(getCurrentPath(), statement.getExpression()))),
                            "Iterator result was not forwarded directly");
                        returns[0]++;
                    }
                    return super.visitReturn(statement, unused);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                    var owner = trees.getElement(getCurrentPath());
                    var use = getCurrentPath().getParentPath().getLeaf();
                    boolean direct = next && callback.equals(owner) && use instanceof ReturnTree &&
                        call.getMethodSelect() instanceof IdentifierTree;
                    require(direct || init && call.getMethodSelect().toString().equals("super") &&
                        call.getArguments().isEmpty(), "A cursor may not observe or capture a converted value");
                    return super.visitMethodInvocation(call, unused);
                }
                @Override public Void visitNewClass(NewClassTree create, Void unused) {
                    require(create.getClassBody() == null && create.getArguments().isEmpty() &&
                        getCurrentPath().getParentPath().getLeaf() instanceof ThrowTree &&
                        Set.of("java.lang.IllegalStateException", "java.util.NoSuchElementException")
                            .contains(trees.getElement(getCurrentPath()).getEnclosingElement().toString()),
                        "Unexpected iterator allocation");
                    return super.visitNewClass(create, unused);
                }
                @Override public Void visitIdentifier(IdentifierTree node, Void unused) {
                    if (node.getName().contentEquals("this")) {
                        require(getCurrentPath().getParentPath().getLeaf() instanceof MemberSelectTree field &&
                            trees.getElement(getCurrentPath().getParentPath()) instanceof VariableElement entry &&
                            entry.getEnclosingElement().equals(base) && field.getExpression() == node,
                            "Iterator receiver escapes");
                    }
                    return super.visitIdentifier(node, unused);
                }
                @Override public Void visitMemberReference(MemberReferenceTree node, Void unused) {
                    throw new IllegalArgumentException("Captured iterator callback");
                }
                @Override public Void visitClass(ClassTree nested, Void unused) {
                    throw new IllegalArgumentException("Nested cursor observer");
                }
                @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void unused) {
                    throw new IllegalArgumentException("Nested cursor observer");
                }
            }.scan(location, null);
        }
        require(returns[0] > 0, "Missing iterator forwarding method");
        evidence.add("forward:" + callback.getSimpleName() + ":" + returns[0]);
    }

    private boolean masked(ExpressionTree expression, VariableElement parameter) {
        return sameParameter(expression, parameter) || expression instanceof BinaryTree mask &&
            mask.getKind() == Tree.Kind.AND && sameParameter(mask.getLeftOperand(), parameter) &&
            mask.getRightOperand() instanceof LiteralTree literal && literal.getValue() instanceof Integer;
    }

    private boolean sameParameter(Tree node, VariableElement parameter) {
        return node instanceof IdentifierTree && parameter.equals(element(node));
    }

    private void argument(ParameterizedTypeTree generic) {
        require(generic.getTypeArguments().size() == 1, "Expected one direction type parameter");
        token(generic.getTypeArguments().get(0));
    }

    private void shared(Tree expression) {
        require(expression instanceof MemberSelectTree, "Shared direction storage must not be cloned");
        var field = element(expression);
        require(field.getKind() == ElementKind.FIELD && face.equals(field.getEnclosingElement()) &&
            field.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) &&
            field.asType() instanceof ArrayType a && task.getTypes().isSameType(a.getComponentType(), face.asType()),
            "Different native direction table field or access");
        var receiver = ((MemberSelectTree) expression).getExpression();
        require(receiver instanceof IdentifierTree && face.equals(element(receiver)), "Evaluated table qualifier");
        change(expression, "EnumFacing.VALUES", "Direction.BY_INDEX");
        evidence.add("shared-direction");
        reads++;
    }

    private void token(Tree node) {
        require(node instanceof IdentifierTree && face.equals(element(node)), "Wrong direction type");
        change(node, "EnumFacing", "Direction");
    }

    private void change(Tree node, String before, String after) {
        var positions = trees.getSourcePositions();
        int start = Math.toIntExact(positions.getStartPosition(unit,node));
        int end = Math.toIntExact(positions.getEndPosition(unit,node));
        require(start >= 0 && end > start && source.substring(start,end).equals(legacy ? before : after),
            "Unproved direction table token");
        evidence.add("type:" + before);
        if (legacy) edits.add(new StockGeometryAttribution.Edit(start, end,
            Math.toIntExact(unit.getLineMap().getLineNumber(start)), before, after));
    }

    private Element element(Tree tree) {
        return Objects.requireNonNull(trees.getElement(Objects.requireNonNull(TreePath.getPath(unit, tree))));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
