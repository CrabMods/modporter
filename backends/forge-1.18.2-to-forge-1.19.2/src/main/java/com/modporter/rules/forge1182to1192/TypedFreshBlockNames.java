package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import static com.modporter.rules.forge1182to1192.TypedCommittedBlockRoundTrip.*;

/** A method-local fresh stock block, followed by one explicit assignment and one string projection. */
final class TypedFreshBlockNames {
    static final String BRIDGE = "com.modporter.compat.forge1192.blocknames.BlockNames";
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String MATERIAL = "net.minecraft.world.level.material.Material";
    private static final String PROPERTIES = "net.minecraft.world.level.block.state.BlockBehaviour.Properties";
    private static final String ENTRY = "net.minecraftforge.registries.ForgeRegistryEntry";
    private static final String STRING = "java.lang.String";
    private static final String MODIFIABLE = "net.minecraftforge.registries.IForgeRegistryModifiable";

    record Span(int first, int last, String original, String replacement) {}
    record Binding(String path, String host, String local, String material, String assign, List<String> values,
                   String projection, boolean nullableCheck) {}
    record Rewrite(String path, int line, Span setter, Span getter, Binding binding) {}
    record Plan(Map<String, String> sources, Map<String, HistoricJavaAttribution.Postimage> staged,
                List<Rewrite> edits) {}

    private static void check(boolean ok, String why) {
        if (!ok) throw new IllegalArgumentException(why);
    }

    private static String raw(HistoricJavaAttribution.Unit u, Tree tree) {
        int start = position(u, tree, false), end = position(u, tree, true);
        check(start >= 0 && end > start && end <= u.source().length(), "Unproved block name source span");
        return u.source().substring(start, end);
    }

    private static Span replace(HistoricJavaAttribution.Unit u, Tree tree, String expected, String replacement) {
        String text = raw(u, tree);
        check(text.equals(expected), "Noncanonical member, comment or type argument in block name edit");
        return new Span(position(u, tree, false), position(u, tree, true), text, replacement);
    }

    private static final String RUNTIME = "e6f42a7883c97050aa70642f36ea36b0fb93a94773b923eae417b3ac205506b9";

    static java.nio.file.Path runtime(String declared, String path) throws Exception {
        var p = java.nio.file.Path.of(path);
        check(declared.equals(RUNTIME) && p.isAbsolute() && p.normalize().equals(p) && p.toString().equals(path) &&
            p.toRealPath().equals(p) && p.getFileName().toString().endsWith(".jar") &&
            java.nio.file.Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
            java.nio.file.Files.size(p) == 7658, "Missing exact legacy block names runtime");
        try (var stream = java.nio.file.Files.newInputStream(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            var bytes = stream.readNBytes(7659);
            var hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            check(bytes.length == 7658 && HexFormat.of().formatHex(hash).equals(RUNTIME),
                "Changed legacy block names runtime");
        }
        return p;
    }

    private static ExpressionTree peel(ExpressionTree t) {
        while (t instanceof ParenthesizedTree p) t = p.getExpression();
        return t;
    }

    private static boolean locked(HistoricJavaAttribution.Unit u, StatementTree first) {
        if (!(first instanceof IfTree branch) || branch.getElseStatement() != null ||
            !(peel(branch.getCondition()) instanceof UnaryTree condition) ||
            condition.getKind() != Tree.Kind.LOGICAL_COMPLEMENT ||
            !(peel(condition.getExpression()) instanceof MethodInvocationTree call) ||
            !member(u, call, MODIFIABLE, "isLocked", 0) ||
            !(call.getMethodSelect() instanceof MemberSelectTree select) ||
            !(peel(select.getExpression()) instanceof TypeCastTree cast) ||
            !exact(u, type(u, cast), MODIFIABLE) || !nativeRegistry(u, peel(cast.getExpression()))) return false;
        var exit = branch.getThenStatement();
        if (exit instanceof BlockTree b && b.getStatements().size() == 1) exit = b.getStatements().get(0);
        return exit instanceof ThrowTree || (exit instanceof ReturnTree ret &&
            ret.getExpression() instanceof LiteralTree);
    }

    private static String stockBlock(HistoricJavaAttribution.Unit u, VariableTree local, Element block) {
        check(block instanceof VariableElement && block.getKind() == ElementKind.LOCAL_VARIABLE &&
            exact(u, block.asType(), BLOCK), "Expected a local Block");
        check(local.getInitializer() instanceof NewClassTree, "Not a fresh block allocation");
        var creation = (NewClassTree) local.getInitializer();
        check(creation.getClassBody() == null && creation.getEnclosingExpression() == null &&
            creation.getTypeArguments().isEmpty() && exact(u, type(u, creation), BLOCK) &&
            binding(u, creation) instanceof ExecutableElement ctor && owner(u, ctor, BLOCK) &&
            ctor.getParameters().size() == 1 && exact(u, ctor.getParameters().get(0).asType(), PROPERTIES) &&
            creation.getArguments().size() == 1 && creation.getArguments().get(0) instanceof MethodInvocationTree,
            "Unproved stock Block constructor");
        var factory = (MethodInvocationTree) creation.getArguments().get(0);
        check(member(u, factory, PROPERTIES, "of", 1) && exact(u, type(u, factory), PROPERTIES) &&
            factory.getMethodSelect() instanceof MemberSelectTree select &&
            binding(u, select.getExpression()) instanceof TypeElement && factory.getTypeArguments().isEmpty(),
            "Not a stock material properties factory");
        var material = factory.getArguments().get(0);
        check(material instanceof MemberSelectTree field && binding(u, field.getExpression()) instanceof TypeElement &&
            binding(u, material) instanceof VariableElement v && owner(u, v, MATERIAL) &&
            exact(u, v.asType(), MATERIAL) && v.getModifiers().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL)),
            "Expected a stock material constant");
        return raw(u, material);
    }

    private static String literal(HistoricJavaAttribution.Unit u, ExpressionTree e, String pattern) {
        check(e instanceof LiteralTree v && v.getValue() instanceof String && exact(u, type(u,e), STRING),
            "Expected a literal block name");
        String value = (String)((LiteralTree)e).getValue();
        check(value.length() <= 256 && value.matches(pattern) && raw(u,e).equals("\"" + value + "\""),
            "Ambiguous spelling or escaped resource identifier");
        return value;
    }

    private record Input(String key, String shape, String text) {}

    private static Input payload(HistoricJavaAttribution.Unit u, List<? extends ExpressionTree> args, boolean target) {
        String namespace = "[a-z0-9][a-z0-9_.-]*", path = "[a-z0-9_][a-z0-9_./-]*";
        if (args.size() == 2) {
            String key = literal(u, args.get(0), namespace) + ":" + literal(u, args.get(1), path);
            return new Input(key, "pair", raw(u, args.get(0)) + ", " + raw(u, args.get(1)));
        }
        check(args.size() == 1, "Unsupported block assignment arity");
        var only = args.get(0);
        if (only instanceof LiteralTree) return new Input(literal(u, only, namespace + ":" + path), "single", raw(u, only));
        List<? extends ExpressionTree> pieces;
        String prefix;
        if (!target) {
            check(only instanceof NewClassTree key && key.getClassBody() == null &&
                key.getEnclosingExpression() == null && key.getTypeArguments().isEmpty() &&
                binding(u, key) instanceof ExecutableElement ctor && owner(u, ctor, LOCATION) &&
                exact(u, type(u, key), LOCATION) && key.getArguments().size() == 2 &&
                ctor.getParameters().stream().allMatch(p -> exact(u, p.asType(), STRING)),
                "Not an explicit resource location");
            var allocation = (NewClassTree) only;
            String identifier = raw(u, allocation.getIdentifier());
            check(identifier.equals(LOCATION) || identifier.equals("ResourceLocation"), "Noncanonical location type");
            prefix = "new " + identifier;
            pieces = allocation.getArguments();
        } else {
            var call = invocation(only);
            check(member(u, call, LOCATION, "fromNamespaceAndPath", 2) &&
                call.getMethodSelect() instanceof MemberSelectTree method &&
                binding(u, method.getExpression()) instanceof TypeElement t && exact(u, t.asType(), LOCATION) &&
                binding(u, method) instanceof ExecutableElement factory && factory.getModifiers().contains(Modifier.STATIC) &&
                factory.getParameters().stream().allMatch(p -> exact(u, p.asType(), STRING)) &&
                exact(u, type(u, call), LOCATION), "Missing native ResourceLocation binary factory");
            prefix = LOCATION + ".fromNamespaceAndPath";
            pieces = call.getArguments();
        }
        var pair = payload(u, pieces, target);
        check(raw(u, only).equals(prefix + "(" + pair.text() + ")"), "Noncanonical resource location arguments");
        return new Input(pair.key(), "location", LOCATION + ".fromNamespaceAndPath(" + pair.text() + ")");
    }

    private static boolean local(HistoricJavaAttribution.Unit u, ExpressionTree e, Element variable) {
        return e instanceof IdentifierTree && variable.equals(binding(u, e)) && exact(u, type(u, e), BLOCK);
    }

    private static List<? extends ExpressionTree> link(HistoricJavaAttribution.Unit u, MethodInvocationTree call,
                                                       Element variable, boolean target, boolean read) {
        var arguments = call.getArguments();
        check(call.getTypeArguments().isEmpty() && call.getMethodSelect() instanceof MemberSelectTree,
            "Expected a fully attributed simple member");
        var select = (MemberSelectTree) call.getMethodSelect();
        var args = arguments.size();
        if (!target) {
            check(member(u, call, ENTRY, read ? "getRegistryName" : "setRegistryName", args) &&
                local(u, select.getExpression(), variable), "Not the fresh value's native registry member");
        } else {
            check(args >= 1 && local(u, arguments.get(0), variable) &&
                member(u, call, BRIDGE, read ? "read" : "assign", args) &&
                binding(u, select.getExpression()) instanceof TypeElement owner &&
                exact(u, owner.asType(), BRIDGE) && raw(u, select.getExpression()).equals(BRIDGE),
                "Target bridge does not bind the proved value");
            arguments = arguments.subList(1, args);
        }
        check(read ? arguments.isEmpty() && exact(u, type(u, call), LOCATION) :
            (arguments.size() == 1 || arguments.size() == 2) && exact(u, type(u, call), BLOCK),
            "Unexpected typed block name overload");
        return arguments;
    }

    private static MethodInvocationTree invocation(ExpressionTree tree) {
        check(tree instanceof MethodInvocationTree, "Expected exactly one call here");
        return (MethodInvocationTree) tree;
    }

    private static boolean isCheck(HistoricJavaAttribution.Unit u, MethodInvocationTree test) {
        return member(u, test, "java.util.Objects", "requireNonNull", 1) &&
            test.getMethodSelect() instanceof MemberSelectTree named &&
            binding(u, named.getExpression()) instanceof TypeElement &&
            exact(u, type(u, test), LOCATION) && test.getTypeArguments().isEmpty();
    }

    private static final Set<String> METHODS = Set.of("getRegistryName", "setRegistryName");

    // No partial conversion: a reference, unpaired access or unrelated spelling in the same graph holds the lot.
    private static Set<Integer> sites(HistoricJavaAttribution.Unit u, boolean target) {
        var result = new HashSet<Integer>();
        new TreePathScanner<Void, Void>() {
            private void observe(Tree reference, CharSequence name) {
                boolean legacy = METHODS.contains(name.toString());
                boolean shared = (name.toString().equals("assign") || name.toString().equals("read")) &&
                    binding(u, reference) instanceof ExecutableElement m && owner(u,m,BRIDGE);
                if (!legacy && !shared) return;
                var parent = getCurrentPath().getParentPath().getLeaf();
                check(target == shared && parent instanceof MethodInvocationTree c && c.getMethodSelect() == reference,
                    "Unpaired or ambiguous block-name access");
                check(result.add(position(u, parent, false)), "Overlapping block access");
            }
            @Override public Void visitMemberReference(MemberReferenceTree ref, Void unused) {
                observe(ref, ref.getName());
                return super.visitMemberReference(ref, unused);
            }
            @Override public Void visitIdentifier(IdentifierTree id, Void unused) {
                observe(id, id.getName());
                return super.visitIdentifier(id, unused);
            }
            @Override public Void visitMemberSelect(MemberSelectTree select, Void unused) {
                observe(select, select.getIdentifier());
                return super.visitMemberSelect(select, unused);
            }
        }.scan(u.tree(),null);
        return result;
    }

    private static Rewrite prove(HistoricJavaAttribution.Unit u, MethodTree method, Set<Integer> available,
                                 boolean target) {
        check(binding(u, method) instanceof ExecutableElement e &&
            e.getEnclosingElement() instanceof TypeElement host && host.getNestingKind() == NestingKind.TOP_LEVEL &&
            e.getModifiers().contains(Modifier.STATIC) && method.getParameters().isEmpty() &&
            method.getTypeParameters().isEmpty() && exact(u, e.getReturnType(), STRING),
            "Expected a top-level static String method with no arguments");
        var e = (ExecutableElement) binding(u, method);
        var statements = method.getBody().getStatements();
        check(statements.size() == 4 && locked(u, statements.get(0)) &&
            statements.get(1) instanceof VariableTree &&
            statements.get(2) instanceof ExpressionStatementTree && statements.get(3) instanceof ReturnTree,
            "Missing original lock test, allocation, direct setter or return expression");
        var variable = (VariableTree) statements.get(1);
        var block = binding(u, variable);
        String stock = stockBlock(u, variable, block);
        String localName = block.getSimpleName().toString();
        var setter = invocation(((ExpressionStatementTree) statements.get(2)).getExpression());
        var args = link(u, setter, block, target, false);
        Input input = payload(u, args, target);
        String text = String.join(", ", args.stream().map(arg -> raw(u, arg)).toList());
        String oldSet = localName + ".setRegistryName(" + text + ")";
        String newSet = BRIDGE + ".assign(" + localName + ", " + input.text() + ")";
        var put = replace(u, setter, target ? newSet : oldSet, newSet);

        var projection = invocation(((ReturnTree) statements.get(3)).getExpression());
        check(projection.getMethodSelect() instanceof MemberSelectTree && projection.getTypeArguments().isEmpty(),
            "Missing direct ResourceLocation projection");
        var member = (MemberSelectTree) projection.getMethodSelect();
        var name = member.getIdentifier().toString();
        check(Set.of("getPath","getNamespace","toString").contains(name) && member(u, projection, LOCATION, name, 0)
            && exact(u, type(u, projection), STRING), "Unsupported ResourceLocation projection");
        var getter = invocation(member.getExpression());
        boolean nullable = isCheck(u, getter);
        if (nullable) getter = invocation(getter.getArguments().get(0));
        link(u, getter, block, target, true);
        String oldGet = localName + ".getRegistryName()";
        String newGet = BRIDGE + ".read(" + localName + ")";
        var get = replace(u, getter, target ? newGet : oldGet, newGet);
        check(put.last() < get.first() && available.remove(put.first()) && available.remove(get.first()),
            "Incomplete fresh Block setter/getter transaction");

        String host = ((TypeElement)e.getEnclosingElement()).getQualifiedName() + "#" + e.getSimpleName();
        return new Rewrite(u.relativePath(), (int)u.tree().getLineMap().getLineNumber(put.first()), put, get,
            new Binding(u.relativePath(), host, localName, stock, input.shape(), List.of(input.key(), input.text()), name, nullable));
    }

    private static List<Rewrite> scan(HistoricJavaAttribution.Unit u, boolean target) {
        var sites = sites(u, target);
        var methods = new ArrayList<Rewrite>();
        for (Tree type : u.tree().getTypeDecls()) if (type instanceof ClassTree cls) {
            for (Tree element : cls.getMembers()) if (element instanceof MethodTree method &&
                method.getBody() != null && method.getReturnType() != null) {
                int start = position(u, method, false), end = position(u, method, true);
                if (sites.stream().anyMatch(site -> start <= site && site < end))
                    methods.add(prove(u, method, sites, target));
            }
        }
        check(sites.isEmpty(), "Unpaired block names outside a closed method");
        return List.copyOf(methods);
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units) {
        var staged = new TreeMap<String, HistoricJavaAttribution.Postimage>();
        var sources = new TreeMap<String, String>();
        var edits = new ArrayList<Rewrite>();
        for (var u : units) {
            String pkg = u.tree().getPackageName() == null ? "" : u.tree().getPackageName().toString();
            check(!pkg.equals(BRIDGE.substring(0, BRIDGE.lastIndexOf('.'))), "Embedded runtime source package");
            check(sources.put(u.relativePath(), u.source()) == null, "Repeated source path");
            var local = scan(u, false);
            if (local.isEmpty()) continue;
            var buffer = new StringBuilder(u.source());
            int boundary = buffer.length();
            for (int index = local.size()-1; index >= 0; --index) {
                var part = local.get(index);
                for (Span span : List.of(part.getter(), part.setter())) {
                    check(span.last() <= boundary && buffer.substring(span.first(),span.last()).equals(span.original()),
                        "Overlapping or stale explicit block name edits");
                    buffer.replace(span.first(), span.last(), span.replacement());
                    boundary = span.first();
                }
            }
            edits.addAll(local);
            staged.put(u.relativePath(), new HistoricJavaAttribution.Postimage(u.sourceSha(), buffer.toString()));
        }
        check(!edits.isEmpty(), "No proved fresh Block name pair");
        return new Plan(Map.copyOf(sources), Map.copyOf(staged), List.copyOf(edits));
    }

    static boolean verify(List<HistoricJavaAttribution.Unit> units, Plan plan) {
        var all = new ArrayList<Binding>();
        var found = new HashSet<String>();
        for (var u : units) {
            String path = u.relativePath();
            var expected = plan.staged().get(path);
            check(found.add(path) && u.source().equals(expected == null ? plan.sources().get(path) : expected.source()),
                "Incomplete fresh block name postimage");
            for (var step : scan(u, true)) all.add(step.binding());
        }
        check(found.equals(plan.sources().keySet()) &&
            all.equals(plan.edits().stream().map(Rewrite::binding).toList()), "Changed block-name bindings");
        return true;
    }
}
