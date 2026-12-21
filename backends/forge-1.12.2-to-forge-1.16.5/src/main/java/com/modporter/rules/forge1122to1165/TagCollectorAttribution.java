package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreePathScanner;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import static com.modporter.rules.forge1122to1165.StableProjectAttribution.*;

/** Preserve ListTag accumulation rather than changing rejected tags into exceptions. */
final class TagCollectorAttribution {
    private static final String PREFIX = "net.minecraft.nbt.";
    private static final String BUF = "io.netty.buffer.ByteBuf";
    private static final String COLLECTOR = "java.util.stream.Collector";
    private static final String APPEND = "modporter$append";
    private static final String MERGE = "modporter$merge";
    private static final String ACCUMULATOR =
        "private static void " + APPEND + "(ListNBT list, INBT tag) {\n" +
        "        if (!list.addNBTByIndex(list.size(), tag)) {\n" +
        "            org.apache.logging.log4j.LogManager.getLogger(\"net.minecraft.nbt.NBTTagList\").warn(\n" +
        "                tag == net.minecraft.nbt.EndNBT.INSTANCE ? \"Invalid TagEnd added to ListTag\" :\n" +
        "                    \"Adding mismatching tag types to tag list\");\n" +
        "        }\n" +
        "    }";
    private static final String COMBINER =
        "private static void " + MERGE + "(ListNBT first, ListNBT second) {\n" +
        "        java.util.Objects.requireNonNull(first);\n" +
        "        second.forEach(item -> {\n" +
        "            int before = first.size();\n" +
        "            " + APPEND + "(first, item);\n" +
        "            if (first == second && first.size() != before)\n" +
        "                throw new java.util.ConcurrentModificationException();\n" +
        "        });\n" +
        "    }";
    private static final Set<String> STANDARD = Set.of(
        "java.util.Arrays", "java.util.Collections", "java.util.EnumSet", "java.util.Set",
        "java.util.function.BiConsumer", "java.util.function.BinaryOperator", "java.util.function.Function",
        "java.util.function.Supplier", COLLECTOR, BUF, "io.netty.buffer.Unpooled");

    static Map<Path, Plan> inspect(Session session, List<Path> binaries, Map<Path, String> sources, Set<Path> selected,
                                   boolean legacy) throws IOException {
        return session.compile(binaries, sources, selected, legacy, (u, old) -> new TagCollectorAttribution(u, old).verify(),
            (u, old) -> {
                var base = u.binary(PREFIX + (old ? "NBTBase" : "INBT"));
                // A project-defined tag can report ID 0 without being the native End tag, or
                // implement an effectful iterator/getId. A third ID read is not a safe discriminator.
                new TreePathScanner<Void, Void>() {
                    @Override public Void visitClass(ClassTree node, Void ignored) {
                        var symbol = u.trees().getElement(getCurrentPath());
                        require(symbol != null && !u.task().getTypes().isSubtype(symbol.asType(), base.asType()),
                            "Unverified source-defined NBT implementation");
                        return super.visitClass(node, ignored);
                    }
                }.scan(u.declarations(), null);
            });
    }

    private final Unit unit;
    private final boolean legacy;
    private final ClassTree declaration;
    private final TypeElement owner, tag, list;
    private final Map<String, String> roles;
    private final Map<Element, Boolean> flags = new HashMap<>();
    private final Set<Boolean> kinds = new HashSet<>();
    private final Set<String> helpers = new HashSet<>();
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<Tree> replaced = Collections.newSetFromMap(new IdentityHashMap<>());

    private TagCollectorAttribution(Unit unit, boolean old) {
        this.unit = unit;
        legacy = old;
        declaration = (ClassTree) unit.declarations().getTypeDecls().get(0);
        owner = (TypeElement) unit.element(declaration);
        tag = unit.binary(PREFIX + (legacy ? "NBTBase" : "INBT"));
        list = unit.binary(PREFIX + (legacy ? "NBTTagList" : "ListNBT"));
        roles = Map.of("NBTBase", "INBT", "NBTTagList", "ListNBT", "NBTTagByteArray", "ByteArrayNBT");
    }

    private Plan verify() {
        require(declaration.getKind() == Tree.Kind.CLASS && declaration.getModifiers().getAnnotations().isEmpty() &&
            declaration.getTypeParameters().isEmpty() && declaration.getExtendsClause() == null &&
            declaration.getImplementsClause().isEmpty(), "Expected a standalone collector factory");
        evidence.add("owner:" + owner.getQualifiedName());
        Set<Element> imports = new HashSet<>();
        for (var entry : unit.declarations().getImports()) {
            var name = entry.getQualifiedIdentifier();
            var type = (TypeElement) unit.element(name);
            String shortName = type.getSimpleName().toString();
            require(!entry.isStatic() && imports.add(type) && type.equals(unit.binary(type.getQualifiedName().toString())),
                "Only canonical collector imports are supported");
            if (STANDARD.contains(type.getQualifiedName().toString())) continue;
            require(type.getQualifiedName().contentEquals(PREFIX + shortName) &&
                (legacy ? roles.containsKey(shortName) : roles.containsValue(shortName)), "Unexpected collector import");
            if (legacy) edits.add(unit.span(name, PREFIX + shortName, PREFIX + roles.get(shortName)));
        }
        require(imports.contains(tag) && imports.contains(list) && imports.contains(unit.binary(COLLECTOR)),
            "List, tag and JDK collector imports required");
        for (var member : declaration.getMembers()) if (member instanceof VariableTree field) inspectFlags(field);
        for (var member : declaration.getMembers()) {
            if (member instanceof VariableTree) continue;
            require(member instanceof MethodTree, "Unknown collector member");
            var method = (MethodTree) member;
            var op = (ExecutableElement) unit.element(method);
            if (op.getKind() == ElementKind.CONSTRUCTOR) {
                require(end(method) < 0, "Only an implicit constructor is supported");
                continue;
            }
            String name = op.getSimpleName().toString();
            if (name.equals(APPEND) || name.equals(MERGE)) {
                require(!legacy && helpers.add(name) && raw(method).equals(name.equals(APPEND) ? ACCUMULATOR : COMBINER),
                    "Unknown or stale tag compatibility method");
                verifyHelper(method);
                continue;
            }
            verifyFactory(method, op);
        }
        require(kinds.contains(false) && flags.size() == kinds.size(), "Missing complete list collector or flags");
        if (legacy) {
            collectTypes();
            int last = end(declaration) - 1;
            require(unit.source().charAt(last) == '}', "Noncanonical collector closing span");
            edits.add(new Edit(last, last + 1, Math.toIntExact(unit.declarations().getLineMap().getLineNumber(last)),
                "}", "\n    " + ACCUMULATOR + "\n\n    " + COMBINER + "\n}"));
        } else {
            require(helpers.equals(Set.of(APPEND, MERGE)), "Missing compatibility methods");
            unit.binary(PREFIX + "EndNBT");
            unit.binary("org.apache.logging.log4j.LogManager");
            unit.binary("org.apache.logging.log4j.Logger");
        }
        edits.sort(Comparator.comparingInt(Edit::start));
        // javac may expose an anonymous collector's parameterization twice: as
        // the allocation type and as its anonymous implementation's supertype.
        // Collapse identical source edits only. Different replacements or unequal
        // intervals still reach the ordinary overlap check and fail closed.
        return new Plan(edits.stream().distinct().toList(), List.copyOf(evidence));
    }

    private void verifyHelper(MethodTree method) {
        var allowed = Map.of("addNBTByIndex", list, "size", list, APPEND, owner,
            "getLogger", unit.binary("org.apache.logging.log4j.LogManager"),
            "warn", unit.binary("org.apache.logging.log4j.Logger"),
            "forEach", unit.binary("java.lang.Iterable"), "requireNonNull", unit.binary("java.util.Objects"));
        new com.sun.source.util.TreeScanner<Void, Void>() {
            @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void ignored) {
                var target = (ExecutableElement) unit.element(tree);
                require(target.getEnclosingElement().equals(allowed.get(target.getSimpleName().toString())),
                    "Collector helper was rebound to a foreign method");
                return super.visitMethodInvocation(tree, ignored);
            }
            @Override public Void visitMemberSelect(MemberSelectTree tree, Void ignored) {
                if (tree.getIdentifier().contentEquals("INSTANCE"))
                    require(unit.element(tree).getEnclosingElement().equals(unit.binary(PREFIX + "EndNBT")),
                        "Incorrect native end marker");
                return super.visitMemberSelect(tree, ignored);
            }
            @Override public Void visitNewClass(NewClassTree tree, Void ignored) {
                require(unit.element(tree).getEnclosingElement().equals(unit.binary("java.util.ConcurrentModificationException")),
                    "Unbound iterator failure");
                return super.visitNewClass(tree, ignored);
            }
        }.scan(method.getBody(), null);
    }

    private void inspectFlags(VariableTree field) {
        var binding = unit.element(field);
        require(binding.getModifiers().equals(Set.of(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)) &&
            field.getModifiers().getAnnotations().isEmpty() && field.getInitializer() instanceof MethodInvocationTree &&
            binding.asType().toString().equals("java.util.Set<java.util.stream.Collector.Characteristics>"),
            "Collector flags must be a private immutable set");
        var call = (MethodInvocationTree) field.getInitializer();
        var op = (ExecutableElement) unit.element(call);
        boolean identity = op.getSimpleName().contentEquals("unmodifiableSet");
        String expected = identity ? "Collections.unmodifiableSet(EnumSet.of(Collector.Characteristics.IDENTITY_FINISH))"
            : "Collections.emptySet()";
        require(call.toString().equals(expected) && unit.binary("java.util.Collections").equals(op.getEnclosingElement()) &&
            !flags.containsValue(identity), "Unexpected collector characteristics");
        flags.put(binding, identity);
        evidence.add("flags:" + binding.getSimpleName() + ":" + identity);
    }

    private void verifyFactory(MethodTree method, ExecutableElement op) {
        boolean bytes = !op.getParameters().isEmpty();
        require(kinds.add(bytes) && op.getModifiers().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
            method.getModifiers().getAnnotations().isEmpty() && op.getTypeParameters().size() == 1 && !op.isVarArgs() &&
            method.getBody() != null && method.getThrows().isEmpty() && method.getReceiverParameter() == null,
            "Expected one typed factory per collector kind");
        var parameter = op.getTypeParameters().get(0);
        String t = parameter.getSimpleName().toString();
        String base = list.getQualifiedName().toString();
        String array = PREFIX + (legacy ? "NBTTagByteArray" : "ByteArrayNBT");
        String expected = COLLECTOR + "<" + t + "," + (bytes ? "?," + array : base + "," + base) + ">";
        require(op.getReturnType().toString().equals(expected) && parameter.getBounds().size() == 1 &&
            parameter.getBounds().get(0).toString().equals(bytes ? "java.lang.Object" : tag.getQualifiedName().toString()),
            "Wrong collector type or generic bound");
        if (bytes) require(op.getParameters().size() == 1 && op.getParameters().get(0).asType().toString()
            .equals("java.util.function.BiConsumer<" + BUF + "," + t + ">"), "Expected supplied ByteBuf accumulator");
        var returned = returns(method);
        require(returned instanceof NewClassTree, "Factory must create a fresh collector");
        var ctor = (NewClassTree) returned;
        require(ctor.getClassBody() != null && ctor.getEnclosingExpression() == null && ctor.getArguments().isEmpty() &&
            ctor.getTypeArguments().isEmpty() && ctor.getIdentifier() instanceof ParameterizedTypeTree &&
            unit.element(((ParameterizedTypeTree) ctor.getIdentifier()).getType()).equals(unit.binary(COLLECTOR)),
            "Expected direct anonymous JDK collector");
        evidence.add("factory:" + op.getSimpleName() + ":" + bytes);
        var overrides = new HashSet<String>();
        for (var member : ctor.getClassBody().getMembers()) {
            require(member instanceof MethodTree, "Stateful collectors are unsupported");
            var declaration = (MethodTree) member;
            var symbol = (ExecutableElement) unit.element(member);
            if (symbol.getKind() == ElementKind.CONSTRUCTOR && end(member) < 0) continue;
            var name = symbol.getSimpleName().toString();
            require(overrides.add(name) && symbol.getModifiers().equals(Set.of(Modifier.PUBLIC)) &&
                symbol.getTypeParameters().isEmpty() && symbol.getParameters().isEmpty() &&
                declaration.getThrows().isEmpty() && declaration.getBody() != null &&
                declaration.getModifiers().getAnnotations().stream().allMatch(a ->
                    unit.element(a.getAnnotationType()).equals(unit.binary("java.lang.Override"))),
                "Collector lifecycle methods must be direct public overrides");
            var result = returns(declaration);
            switch (name) {
                case "supplier" -> reference(result, bytes ? unit.binary("io.netty.buffer.Unpooled") : list,
                    bytes ? "buffer" : "<init>");
                case "accumulator" -> {
                    if (bytes) require(result instanceof IdentifierTree && unit.element(result).equals(op.getParameters().get(0)),
                        "The provided buffer accumulator must be returned unchanged");
                    else {
                        reference(result, legacy ? list : owner, legacy ? "appendTag" : APPEND);
                        if (legacy) {
                            edits.add(unit.span(result, "NBTTagList::appendTag", owner.getSimpleName() + "::" + APPEND));
                            replaced.add(result);
                        }
                    }
                }
                case "combiner" -> {
                    if (bytes) reference(result, unit.binary(BUF), "writeBytes");
                    else combine(result);
                }
                case "finisher" -> {
                    if (bytes) byteArray(result);
                    else require(result.toString().equals("Function.identity()") &&
                        unit.element(result).getEnclosingElement().equals(unit.binary("java.util.function.Function")),
                        "A list finisher must preserve the accumulator identity");
                }
                case "characteristics" -> require(result instanceof IdentifierTree &&
                    Boolean.valueOf(!bytes).equals(flags.get(unit.element(result))), "Wrong collector flags");
                default -> throw new IllegalArgumentException("Unexpected collector member");
            }
            evidence.add("collector:" + name);
        }
        require(overrides.size() == 5, "Every collector method must be authored directly");
    }

    private void reference(ExpressionTree expression, TypeElement source, String name) {
        require(expression instanceof MemberReferenceTree, "Expected a direct method reference");
        var ref = (MemberReferenceTree) expression;
        var method = (ExecutableElement) unit.element(ref);
        require(ref.getQualifierExpression() instanceof IdentifierTree &&
            source.equals(unit.element(ref.getQualifierExpression())) && source.equals(method.getEnclosingElement()) &&
            method.getSimpleName().contentEquals(name) && (ref.getTypeArguments() == null || ref.getTypeArguments().isEmpty()),
            "Changed owner of collector method reference");
        if (name.equals("appendTag")) require(method.getParameters().size() == 1 &&
            method.getParameters().get(0).asType().toString().equals(tag.getQualifiedName().toString()) &&
            method.getReturnType().getKind() == TypeKind.VOID, "Unknown tag insertion API");
        if (name.equals("writeBytes")) require(method.getParameters().size() == 1 &&
            method.getParameters().get(0).asType().toString().equals(BUF) && method.getReturnType().toString().equals(BUF),
            "Only the native buffer-consuming combiner is supported");
    }

    private void combine(ExpressionTree expression) {
        require(expression instanceof LambdaExpressionTree, "Expected an explicit list combiner");
        var lambda = (LambdaExpressionTree) expression;
        require(lambda.getParameters().size() == 2 && lambda.getBody() instanceof BlockTree, "No indirect combiner");
        var left = unit.element(lambda.getParameters().get(0));
        var right = unit.element(lambda.getParameters().get(1));
        require(left.asType().toString().equals(list.getQualifiedName().toString()) &&
            right.asType().toString().equals(list.getQualifiedName().toString()), "List combiner types changed");
        var statements = ((BlockTree) lambda.getBody()).getStatements();
        require(statements.size() == 2 && statements.get(0) instanceof ExpressionStatementTree call &&
            call.getExpression() instanceof MethodInvocationTree && statements.get(1) instanceof ReturnTree ret &&
            ret.getExpression() instanceof IdentifierTree && unit.element(ret.getExpression()).equals(left),
            "Expected one ordered merge returning its first list");
        var call = (MethodInvocationTree) ((ExpressionStatementTree) statements.get(0)).getExpression();
        var method = (ExecutableElement) unit.element(call);
        String first = left.getSimpleName().toString(), second = right.getSimpleName().toString();
        String prior = second + ".forEach(" + first + "::appendTag)";
        String next = MERGE + "(" + first + ", " + second + ")";
        if (legacy) {
            require(call.getMethodSelect() instanceof MemberSelectTree select &&
                right.equals(unit.element(select.getExpression())) &&
                method.getEnclosingElement().equals(unit.binary("java.lang.Iterable")) &&
                method.getSimpleName().contentEquals("forEach") && call.getArguments().size() == 1 &&
                call.getArguments().get(0) instanceof MemberReferenceTree append &&
                unit.element(append.getQualifierExpression()).equals(left) && unit.element(append).getEnclosingElement().equals(list) &&
                unit.element(append).getSimpleName().contentEquals("appendTag"), "Unverified merge traversal or receiver");
            edits.add(unit.span(call, prior, next));
            replaced.add(call);
        } else {
            require(method.getEnclosingElement().equals(owner) && method.getSimpleName().contentEquals(MERGE) &&
                raw(call).equals(next) && unit.element(call.getArguments().get(0)).equals(left) &&
                unit.element(call.getArguments().get(1)).equals(right), "Invalid bound combiner order");
        }
    }

    private void byteArray(ExpressionTree expression) {
        require(expression instanceof LambdaExpressionTree, "Expected one direct byte array finisher");
        var lambda = (LambdaExpressionTree) expression;
        require(lambda.getParameters().size() == 1 && lambda.getBody() instanceof NewClassTree, "No buffer escape");
        var input = unit.element(lambda.getParameters().get(0));
        String buf = input.getSimpleName().toString();
        var ctor = (NewClassTree) lambda.getBody();
        var op = (ExecutableElement) unit.element(ctor);
        String array = legacy ? "NBTTagByteArray" : "ByteArrayNBT";
        require(input.asType().toString().equals(BUF) && op.getEnclosingElement().equals(unit.binary(PREFIX + array)) &&
            op.getParameters().size() == 1 && op.getParameters().get(0).asType().toString().equals("byte[]") &&
            ctor.getArguments().size() == 1 && ctor.getClassBody() == null &&
            ctor.getArguments().get(0) instanceof ConditionalExpressionTree, "Unverified native byte-array constructor");
        var choice = (ConditionalExpressionTree) ctor.getArguments().get(0);
        require(choice.getCondition().toString().equals(buf + ".writerIndex() < " + buf + ".capacity()") &&
            choice.getTrueExpression().toString().equals("Arrays.copyOf(" + buf + ".array(), " + buf + ".writerIndex())") &&
            choice.getFalseExpression().toString().equals(buf + ".array()") &&
            unit.element(choice.getTrueExpression()).getEnclosingElement().equals(unit.binary("java.util.Arrays")) &&
            unit.element(choice.getFalseExpression()).getEnclosingElement().equals(unit.binary(BUF)),
            "The full-capacity backing array and sub-capacity copied prefix have distinct alias contracts");
    }

    private void collectTypes() {
        new TreePathScanner<Void, Void>() {
            @Override public Void scan(Tree node, Void unused) {
                return replaced.contains(node) ? null : super.scan(node, unused);
            }

            @Override public Void visitIdentifier(IdentifierTree tree, Void unused) {
                String name = tree.getName().toString();
                if (roles.containsKey(name) && end(tree) >= 0) {
                    var source = unit.trees().getElement(getCurrentPath());
                    require(source != null && source.equals(unit.binary(PREFIX + name)),
                        "Unverified tag type token inside collector");
                    edits.add(unit.span(tree, name, roles.get(name)));
                }
                return super.visitIdentifier(tree, unused);
            }
        }.scan(com.sun.source.util.TreePath.getPath(unit.declarations(), declaration), null);
    }

    private static ExpressionTree returns(MethodTree method) {
        var block = method.getBody();
        require(block.getStatements().size() == 1 && block.getStatements().get(0) instanceof ReturnTree,
            "Only a single return is supported here");
        return ((ReturnTree) block.getStatements().get(0)).getExpression();
    }

    private int end(Tree tree) {
        return Math.toIntExact(unit.trees().getSourcePositions().getEndPosition(unit.declarations(), tree));
    }

    private String raw(Tree tree) {
        int start = Math.toIntExact(unit.trees().getSourcePositions().getStartPosition(unit.declarations(), tree));
        return unit.source().substring(start, end(tree));
    }
}
