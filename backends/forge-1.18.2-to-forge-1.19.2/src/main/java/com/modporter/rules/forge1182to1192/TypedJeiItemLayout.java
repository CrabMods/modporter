package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

import static com.modporter.rules.forge1182to1192.TypedJeiRecipeRegistration.*;

/**
 * Close an item-only legacy IRecipeCategory over its stock JEI publication.
 * The two historical SDKs must independently resolve this plan; the API 11
 * and shared runtime bindings are checked again before any source is written.
 */
final class TypedJeiItemLayout {
    private TypedJeiItemLayout() {}
    private static final String API = "mezz.jei.api.";
    private static final String LAYOUT = API + "gui.IRecipeLayout";
    private static final String GROUP = API + "gui.ingredient.IGuiItemStackGroup";
    private static final String GENERIC = API + "gui.ingredient.IGuiIngredientGroup";
    private static final String ROWS = API + "ingredients.IIngredients";
    private static final String BUILDER = API + "gui.builder.IRecipeLayoutBuilder";
    private static final String FOCUS = API + "recipe.IFocusGroup";
    private static final String GUI = API + "helpers.IGuiHelper";
    private static final String HELPERS = API + "helpers.IJeiHelpers";
    private static final String TYPES = API + "constants.VanillaTypes";
    private static final String TOKEN = API + "ingredients.IIngredientType";
    private static final String CATEGORY_REGISTRATION = API + "registration.IRecipeCategoryRegistration";
    private static final String ITEM = "net.minecraft.world.item.ItemStack";
    private static final String RUNTIME = "com.modporter.compat.forge1192.jei.LegacyItemLayout";
    private static final String STORAGE = RUNTIME + ".Rows";
    private static final String RENDERER = API + "ingredients.IIngredientRenderer";
    private static final String PREFIX = "modporter$jei";
    private static final String COLLECT = PREFIX + "Collect";
    private static final String PUBLISH = PREFIX + "Layout";
    private static final String HELPER = PREFIX + "Helpers";
    private static final String DRAW = PREFIX + "Renderer";
    private static final String FOCUSES = PREFIX + "Focuses";

    private record Region(String path, int start, int end) {
        boolean contains(String file, long offset) {
            return path.equals(file) && start <= offset && offset < end;
        }
    }
    private record Contract(String category, String plugin, String payload, String helper,
                            String group, String recipe, String rows, int inputs, boolean counted, int outputs) {}
    record Plan(TypedJeiLiveRecipes.Plan live, Contract contract, List<Region> regions,
                List<TypedJeiDrawable.Edit> edits) {
        boolean protectedAt(String path, long position) {
            return regions.stream().anyMatch(r -> r.contains(path, position));
        }
        void verify(List<HistoricJavaAttribution.Unit> units) {
            new Proof(units, live, true).rebind(contract);
        }
    }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units, NamedJeiClaims.Contract category,
                        TypedJeiLiveRecipes.Plan live) {
        var prior = live.catalyst().category();
        need(category.categories().size() == 1 && category.legacyLayouts().equals(Set.of(prior.owner()))
            && category.categories().get(0).identity().equals(prior), "Need one published legacy recipe layout");
        return new Proof(units, live, false).link();
    }
    private static Owner locate(List<HistoricJavaAttribution.Unit> units, String type) {
        Owner found = null;
        for (var u : units) for (var decl : u.tree().getTypeDecls()) {
            if (!(decl instanceof ClassTree c)) continue;
            var e = u.trees().getElement(TreePath.getPath(u.tree(), c));
            if (e instanceof TypeElement t && qn(t).equals(type)) {
                need(found == null, "Duplicate recipe layout authority");
                found = new Owner(u, t, c);
            }
        }
        need(found != null, "Missing top-level recipe layout owner");
        return found;
    }
    private static final class Proof {
        final List<HistoricJavaAttribution.Unit> units;
        final TypedJeiLiveRecipes.Plan live;
        final Owner owner, plugin;
        final String payload;
        final boolean target;
        final List<TypedJeiDrawable.Edit> edits = new ArrayList<>();
        final List<Region> regions = new ArrayList<>();
        final Set<Tree> allowed = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Element> protectedValues = new HashSet<>();

        Proof(List<HistoricJavaAttribution.Unit> units, TypedJeiLiveRecipes.Plan live, boolean target) {
            this.units = units;
            this.live = live;
            this.target = target;
            owner = locate(units, live.catalyst().category().owner());
            plugin = locate(units, live.catalyst().icon().plugin());
            payload = live.catalyst().category().payload();
        }

        private void protect(Owner o, Tree t) {
            o.text(t);
            regions.add(new Region(o.unit().relativePath(), o.start(t), o.end(t)));
        }
        private void edit(Owner o, int start, int end, String replacement) {
            var unit = o.unit();
            String input = unit.source();
            need(!target && start >= 0 && start < end && end <= input.length(), "Missing original layout source");
            String part = input.substring(start, end);
            need(!part.contains("//") && !part.contains("/*") && !part.contains("\\"),
                "Do not erase comments or escaped tokens from migrated scaffolding");
            edits.add(new TypedJeiDrawable.Edit(unit.relativePath(), unit.sourceSha(), input,
                (int)unit.tree().getLineMap().getLineNumber(start), start, end, replacement));
        }
        private String indent(int start) {
            var source = owner.unit().source();
            String s = source.substring(source.lastIndexOf('\n', start - 1) + 1, start);
            return (source.contains("\r\n") ? "\r\n" : "\n") + (s.isBlank() ? s : "");
        }
        private Element variable(VariableTree parameter) {
            need(parameter.getModifiers().getFlags().isEmpty() && parameter.getModifiers().getAnnotations().isEmpty()
                && parameter.getType().getKind() != Tree.Kind.ANNOTATED_TYPE,
                "Unexpected modifiers on a retired parameter");
            return owner.symbol(parameter);
        }
        private void directValue(Tree t, Element value) {
            need(t instanceof IdentifierTree && value.equals(owner.symbol(t)), "Escaped or indirect JEI layout value");
            allowed.add(t);
        }
        private void protectValue(VariableTree t) {
            protectedValues.add(owner.symbol(t));
        }

        private MethodTree callback(String method, String... roles) {
            var m = owner.method(method);
            var e = (ExecutableElement)owner.symbol(m);
            var host = owner.unit().elements().getTypeElement(API + "recipe.category.IRecipeCategory");
            var tags = m.getModifiers().getAnnotations();
            need(host != null && owner.unit().trees().getPath(host) == null &&
                m.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC)) &&
                tags.size() == 1 && is(owner.type(tags.get(0).getAnnotationType()), "java.lang.Override") &&
                !e.isVarArgs() && e.getReturnType().getKind() == TypeKind.VOID && m.getThrows().isEmpty() &&
                m.getReceiverParameter() == null && e.getParameters().size() == roles.length &&
                host.getEnclosedElements().stream().anyMatch(t -> t instanceof ExecutableElement api &&
                    owner.unit().elements().overrides(e, api, owner.element())),
                "Unverified stock JEI callback " + method);
            for (int i = 0; i < roles.length; i++) {
                need(is(variable(m.getParameters().get(i)).asType(), roles[i]), "Different JEI parameter " + i);
            }
            return m;
        }
        private static MethodInvocationTree call(Tree t) {
            if (t instanceof ExpressionStatementTree s) t = s.getExpression();
            need(t instanceof MethodInvocationTree, "Expected a direct JEI item layout call");
            return (MethodInvocationTree)t;
        }
        private ExpressionTree receiver(MethodInvocationTree c, String role, String name, int arity) {
            var e = owner.direct(c, role, name);
            need(c.getMethodSelect() instanceof MemberSelectTree && c.getArguments().size() == arity &&
                e.getParameters().size() == arity && !e.isVarArgs() && !e.getModifiers().contains(Modifier.STATIC),
                "Unproved JEI argument list for " + name);
            return ((MemberSelectTree)c.getMethodSelect()).getExpression();
        }
        private void rowsCall(MethodInvocationTree c, Element rows, String name, int count) {
            directValue(receiver(c, target ? STORAGE : ROWS, name, count), rows);
            var token = c.getArguments().get(0);
            need(TypedJeiRecipeRegistration.payload(owner.type(token), TOKEN).equals(ITEM),
                "A stock ITEM ingredient type is required");
            if (target) {
                need(token instanceof ParenthesizedTree p && p.getExpression() instanceof TypeCastTree,
                    "Missing verified item token projection");
                token = ((TypeCastTree)((ParenthesizedTree)token).getExpression()).getExpression();
            }
            need(token instanceof MemberSelectTree field && qn(owner.symbol(field.getExpression())).equals(TYPES)
                && owner.symbol(token) instanceof VariableElement key && qn(key.getEnclosingElement()).equals(TYPES)
                && key.getSimpleName().contentEquals(target ? "ITEM_STACK" : "ITEM")
                && owner.unit().trees().getPath(key) == null, "Unverified item token");
            if (count == 2) {
                var values = c.getArguments().get(1);
                need(values instanceof IdentifierTree && owner.symbol(values) instanceof VariableElement local &&
                    local.getKind() == ElementKind.LOCAL_VARIABLE &&
                    TypedJeiRecipeRegistration.payload(owner.type(values), LIST).equals(ITEM),
                    "Rows must come from a typed local List<ItemStack>");
            }
        }
        private void collect(MethodTree m) {
            var args = m.getParameters();
            var rows = owner.symbol(args.get(1));
            protectValue(args.get(1));
            var statements = m.getBody().getStatements();
            int n = statements.size();
            need(n >= 2, "Missing the legacy item rows");
            rowsCall(call(statements.get(n-2)), rows, "setInputs", 2);
            rowsCall(call(statements.get(n-1)), rows, "setOutputs", 2);
            if (!target) {
                protect(owner, m);
                edit(owner, owner.start(m), owner.start(m.getBody()), "private void " + COLLECT +
                    "(" + owner.text(args.get(0)) + ", " + STORAGE + " " + args.get(1).getName() + ") ");
            }
        }
        private void bridge() {
            var ctor = owner.method("<init>");
            var init = (ExecutableElement)owner.symbol(ctor);
            need(init.getKind() == ElementKind.CONSTRUCTOR && ctor.getParameters().size() == 1 &&
                ctor.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC)) &&
                ctor.getModifiers().getAnnotations().isEmpty() && ctor.getThrows().isEmpty() &&
                ctor.getReceiverParameter() == null && !init.isVarArgs(), "Indirect GUI construction");
            var arg = ctor.getParameters().get(0);
            var p = variable(arg);
            need(is(p.asType(), target ? HELPERS : GUI), "Changed original GUI helper role");
            var body = ctor.getBody().getStatements();
            need(!body.isEmpty() && owner.end(body.get(0)) < 0, "Explicit super/this constructor invocation");
            if (!target) {
                protect(owner, ctor);
                for (var member : owner.tree().getMembers()) {
                    need(!(member instanceof BlockTree), "Category instance or static initializer");
                    if (member instanceof VariableTree field && field.getInitializer() != null) {
                        need(((VariableElement)owner.symbol(field)).getConstantValue() != null,
                            "An instance initializer could observe the helper lookup");
                    }
                }
                for (int i = 1; i < body.size(); i++) {
                    need(body.get(i) instanceof ExpressionStatementTree s && s.getExpression() instanceof AssignmentTree a &&
                        a.getVariable() instanceof MemberSelectTree left && left.getExpression() instanceof IdentifierTree id &&
                        id.getName().contentEquals("this") && owner.symbol(left) instanceof VariableElement f &&
                        f.getModifiers().equals(Set.of(Modifier.PRIVATE, Modifier.FINAL)) &&
                        is(f.asType(), API + "gui.drawable.IDrawable") && a.getExpression() instanceof MethodInvocationTree,
                        "Unexpected initialization outside the stock GUI role");
                    var a = (AssignmentTree)((ExpressionStatementTree)body.get(i)).getExpression();
                    var c = call(a.getExpression());
                    String name = owner.symbol(c).getSimpleName().toString();
                    need(name.equals("createDrawableIngredient") || name.equals("createBlankDrawable"),
                        "Unobserved GUI construction");
                    directValue(receiver(c, GUI, name, name.equals("createBlankDrawable") ? 2 : 1), p);
                    if (name.equals("createBlankDrawable")) for (var x : c.getArguments()) constant(x);
                }
                protectValue(arg);
                int start = owner.start(ctor), open = owner.start(ctor.getBody()), end = owner.end(ctor);
                String next = indent(start), inner = next + "    ";
                need(owner.unit().source().charAt(open) == '{' && owner.unit().source().charAt(end-1) == '}',
                    "Nonliteral constructor braces");
                edit(owner, start, open + 1, "private final " + RENDERER + "<" + ITEM + "> " + DRAW + ";" +
                    next + "public " + owner.element().getSimpleName() + "(" + HELPERS + " " + HELPER + ") {" +
                    inner + "final " + owner.text(arg) + " = " + HELPER + ".getGuiHelper();");
                edit(owner, end - 1, end, "    this." + DRAW + " = " + HELPER +
                    ".getIngredientManager().getIngredientRenderer(" + TYPES + ".ITEM_STACK);" + next + "}");
            } else {
                need(body.size() >= 4 && body.get(1) instanceof VariableTree gui && gui.getName().contentEquals(
                    live.catalyst().icon().helper()) && is(owner.symbol(gui).asType(), GUI) &&
                    gui.getModifiers().getFlags().equals(Set.of(Modifier.FINAL)), "Unbound new GUI local");
                var gui = (VariableTree)body.get(1);
                directValue(receiver(call(gui.getInitializer()), HELPERS, "getGuiHelper", 0), p);
                var last = body.get(body.size() - 1);
                need(last instanceof ExpressionStatementTree s && s.getExpression() instanceof AssignmentTree a &&
                    owner.symbol(a.getVariable()) instanceof VariableElement f && f.getSimpleName().contentEquals(DRAW) &&
                    f.getModifiers().equals(Set.of(Modifier.PRIVATE, Modifier.FINAL)) &&
                    TypedJeiRecipeRegistration.payload(f.asType(), RENDERER).equals(ITEM), "Changed stock renderer field");
                var renderer = call(((AssignmentTree)((ExpressionStatementTree)last).getExpression()).getExpression());
                var manager = call(receiver(renderer, API + "runtime.IIngredientManager", "getIngredientRenderer", 1));
                directValue(receiver(manager, HELPERS, "getIngredientManager", 0), p);
                need(owner.symbol(renderer.getArguments().get(0)) instanceof VariableElement f &&
                    qn(f.getEnclosingElement()).equals(TYPES) && f.getSimpleName().contentEquals("ITEM_STACK"),
                    "Renderer is not the native item renderer");
                protectValue(arg);
            }
        }

        private static int literal(Tree t) {
            need(t instanceof LiteralTree l && l.getValue() instanceof Integer n && n >= 0,
                "Slot numbering must start from an explicit nonnegative integer");
            return (Integer)((LiteralTree)t).getValue();
        }
        private void constant(ExpressionTree t) {
            arithmetic(t, true);
            need(owner.type(t).getKind() == TypeKind.INT, "Non-integer first slot position");
        }
        // The indexer never called the old display callback. Do not let even the first
        // coordinate evaluate code there, fetch an object, or divide by a runtime zero.
        private void arithmetic(ExpressionTree t, boolean fixed) {
            need(owner.type(t).getKind().isPrimitive(), "Non-primitive slot arithmetic");
            if (t instanceof ParenthesizedTree group) arithmetic(group.getExpression(), fixed);
            else if (t instanceof LiteralTree value) need(value.getValue() instanceof Number, "Nonnumeric coordinate");
            else if (t instanceof IdentifierTree || t instanceof MemberSelectTree) {
                need(owner.symbol(t) instanceof VariableElement v &&
                    (v.getConstantValue() instanceof Number || !fixed && v.getKind() == ElementKind.LOCAL_VARIABLE)
                    && (!(t instanceof MemberSelectTree s) || owner.symbol(s.getExpression()) instanceof TypeElement),
                    "Evaluated, mutable or non-local slot coordinate");
            } else if (t instanceof BinaryTree b && Set.of(Tree.Kind.PLUS, Tree.Kind.MINUS,
                Tree.Kind.MULTIPLY, Tree.Kind.DIVIDE).contains(t.getKind())) {
                arithmetic(b.getLeftOperand(), fixed);
                arithmetic(b.getRightOperand(), fixed);
                if (fixed && b.getKind() == Tree.Kind.DIVIDE)
                    need(literal(b.getRightOperand()) > 0, "Unproven divisor during recipe indexing");
            } else if (!fixed && t instanceof TypeCastTree c) arithmetic(c.getExpression(), false);
            else if (!fixed && t instanceof MethodInvocationTree c) {
                var e = owner.symbol(c);
                need(e != null && Set.of("sin", "cos").contains(e.getSimpleName().toString())
                    && c.getArguments().size() == 1 && owner.typeQualifier(c.getMethodSelect(), e.getEnclosingElement()),
                    "Only stock direct trigonometric helpers may compute slot positions");
                owner.direct(c, "java.lang.Math", e.getSimpleName().toString());
                arithmetic(c.getArguments().get(0), false);
            } else need(false, "Side effects or control flow in slot calculation");
        }
        private void coordinates(StatementTree t) {
            need(t instanceof VariableTree v && v.getInitializer() != null &&
                owner.symbol(v).asType().getKind().isPrimitive(), "Non-local slot calculation");
            arithmetic(((VariableTree)t).getInitializer(), false);
        }
        private ExpressionTree init(StatementTree s, Element group, boolean input, boolean first) {
            var c = call(s);
            directValue(receiver(c, target ? RUNTIME : GROUP, "init", 4), group);
            var args = c.getArguments();
            need(owner.type(args.get(0)).getKind() == TypeKind.INT &&
                args.get(1) instanceof LiteralTree b && Boolean.valueOf(input).equals(b.getValue()),
                "Unproved index or slot role");
            for (int i = 2; i <= 3; i++) {
                if (first) constant(args.get(i)); else arithmetic(args.get(i), false);
            }
            return args.get(0);
        }
        private Element repeated(List<StatementTree> range, Element rows, Element group) {
            need(range.size() >= 3 && range.get(0) instanceof VariableTree size &&
                owner.symbol(size).asType().getKind() == TypeKind.INT &&
                range.get(1) instanceof VariableTree loop && owner.symbol(loop).asType().getKind() == TypeKind.INT &&
                loop.getInitializer() == null && range.get(range.size() - 1) instanceof ForLoopTree,
                "Expected counted additional input slots");
            var size = (VariableTree)range.get(0);
            var count = call(size.getInitializer());
            rowsCall(call(receiver(count, LIST, "size", 0)), rows, "getInputs", 1);
            var i = owner.symbol(range.get(1));
            for (int n = 2; n < range.size() - 1; n++) coordinates(range.get(n));
            var loop = (ForLoopTree)range.get(range.size() - 1);
            need(loop.getInitializer().size() == 1 && loop.getInitializer().get(0) instanceof ExpressionStatementTree s &&
                s.getExpression() instanceof AssignmentTree a && i.equals(owner.symbol(a.getVariable())) &&
                literal(a.getExpression()) == 0 && loop.getCondition() instanceof BinaryTree b &&
                b.getKind() == Tree.Kind.LESS_THAN && i.equals(owner.symbol(b.getLeftOperand())) &&
                b.getRightOperand() instanceof BinaryTree len && len.getKind() == Tree.Kind.MINUS &&
                owner.symbol(size).equals(owner.symbol(len.getLeftOperand())) && literal(len.getRightOperand()) == 1 &&
                loop.getUpdate().size() == 1 && loop.getUpdate().get(0).getExpression() instanceof UnaryTree u &&
                Set.of(Tree.Kind.PREFIX_INCREMENT, Tree.Kind.POSTFIX_INCREMENT).contains(u.getKind()) &&
                i.equals(owner.symbol(u.getExpression())) && loop.getStatement() instanceof BlockTree,
                "Expected fresh increasing inputs numbered one through size minus one");
            var body = ((BlockTree)loop.getStatement()).getStatements();
            need(!body.isEmpty(), "Missing loop input slot");
            for (int n = 0; n < body.size() - 1; n++) coordinates(body.get(n));
            var index = init(body.get(body.size() - 1), group, true, false);
            need(index instanceof BinaryTree j && j.getKind() == Tree.Kind.PLUS &&
                i.equals(owner.symbol(j.getLeftOperand())) && literal(j.getRightOperand()) == 1,
                "Input slot numbering can collide");
            return i;
        }
        private Contract slots(MethodTree layout, List<StatementTree> body, Element rows, Element group) {
            int n = body.size();
            need(n >= 5 && body.get(0) instanceof VariableTree, "Missing item layout rows or display output");
            int at = 1;
            int start = literal(init(body.get(at++), group, true, true));
            while (at < n - 3 && body.get(at) instanceof ExpressionStatementTree) {
                int index = literal(init(body.get(at), group, true, false));
                need(index == (long)start + at - 1, "Need contiguous ascending input slots");
                at++;
            }
            Element counter = null;
            if (at < n - 3) {
                need(start == 0 && at == 2, "The counted layout needs a single slot zero");
                counter = repeated(body.subList(at, n - 3), rows, group);
            }
            var publish = call(body.get(n-3));
            directValue(receiver(publish, target ? RUNTIME : GENERIC, "set", 1), group);
            directValue(publish.getArguments().get(0), rows);
            var output = init(body.get(n-2), group, false, false);
            var explicit = call(body.get(n-1));
            directValue(receiver(explicit, target ? RUNTIME : GROUP, "set", 2), group);
            var dest = explicit.getArguments().get(0);
            if (counter == null) {
                need(literal(output) == (long)start + at - 1 && literal(dest) == literal(output),
                    "Output must set the new distinct slot, not overwrite an input");
            } else {
                need(output instanceof UnaryTree u && u.getKind() == Tree.Kind.PREFIX_INCREMENT &&
                    counter.equals(owner.symbol(u.getExpression())) && dest instanceof IdentifierTree &&
                    counter.equals(owner.symbol(dest)), "Counted output must follow all inputs");
            }
            var fresh = explicit.getArguments().get(1);
            need(is(owner.type(fresh), ITEM), "Expected one fresh visible output stack");
            TypedJeiDrawable.inspectStack(owner.unit(), fresh);
            return new Contract(qn(owner.element()), qn(plugin.element()), payload, live.catalyst().icon().helper(),
                group.getSimpleName().toString(), layout.getParameters().get(1).getName().toString(),
                rows.getSimpleName().toString(), at - 1, counter != null, 1);
        }

        private void imports() {
            var originals = new HashSet<>(Set.of(GROUP, ROWS, LAYOUT));
            for (var t : owner.unit().tree().getImports()) {
                String fqn = t.getQualifiedIdentifier().toString();
                if (originals.remove(fqn)) {
                    need(!target && !t.isStatic() && qn(owner.symbol(t.getQualifiedIdentifier())).equals(fqn),
                        "Unbound legacy layout import");
                    edit(owner, owner.start(t), owner.end(t), "");
                }
            }
            need(target || originals.isEmpty(), "Use unambiguous direct legacy layout imports");
        }
        private void entry() {
            var registration = TypedJeiRecipeRegistration.callback(plugin, "registerCategories", CATEGORY_REGISTRATION);
            var statement = registration.getBody().getStatements().get(0);
            var category = call(statement).getArguments().get(0);
            need(category instanceof NewClassTree n && is(plugin.type(n), qn(owner.element()))
                && n.getArguments().size() == 1, "Unverified category call");
            var e = call(((NewClassTree)category).getArguments().get(0));
            if (!target) {
                protect(plugin, registration);
                plugin.direct(e, HELPERS, "getGuiHelper");
                var helper = ((MemberSelectTree)e.getMethodSelect()).getExpression();
                edit(plugin, plugin.start(e), plugin.end(e), plugin.text(helper));
                e = call(helper);
            }
            plugin.direct(e, CATEGORY_REGISTRATION, "getJeiHelpers");
            need(is(plugin.type(e), HELPERS) && e.getArguments().isEmpty() &&
                e.getMethodSelect() instanceof MemberSelectTree getter &&
                getter.getExpression() instanceof IdentifierTree r &&
                plugin.symbol(r).equals(plugin.symbol(registration.getParameters().get(0))),
                "The registration helper did not originate at the checked publisher");
        }
        private void close() {
            for (var u : units) {
                String pkg = Objects.toString(u.tree().getPackageName(), "");
                need(!pkg.equals("com.modporter.compat") && !pkg.startsWith("com.modporter.compat."),
                    "Source is shadowing the shared layout runtime");
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitIdentifier(IdentifierTree t, Void unused) {
                        var ref = u.trees().getElement(getCurrentPath());
                        need(ref == null || !protectedValues.contains(ref) || allowed.contains(t),
                            "Layout object escapes its verified calls");
                        return super.visitIdentifier(t, unused);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t, Void unused) {
                        var select = t.getMethodSelect();
                        String name = (select instanceof MemberSelectTree s ? s.getIdentifier() :
                            ((IdentifierTree)select).getName()).toString();
                        checkUse(name, t);
                        return super.visitMethodInvocation(t, unused);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t, Void unused) {
                        checkUse(t.getName().toString(), t);
                        return super.visitMemberReference(t, unused);
                    }
                    private void checkUse(String name, Tree t) {
                        if (name.equals("setRecipe") || name.equals("setIngredients") || name.equals(COLLECT)) {
                            var e = u.trees().getElement(getCurrentPath());
                            need(e != null, "Unresolved caller of retired layout API");
                            var role = qn(e.getEnclosingElement());
                            need(allowed.contains(t) || !(role.equals(qn(owner.element())) ||
                                role.equals(API + "recipe.category.IRecipeCategory")), "Authored layout callback caller");
                        }
                    }
                }.scan(u.tree(), null);
            }
        }
        private void common() {
            if (!target) for (var o : List.of(owner, plugin)) {
                String input = o.unit().source();
                need(!input.contains(PREFIX) && !input.contains("\\u"), "Reserved or escaped layout identifier");
            }
            // Slotted widgets have their own drawable list. Never hide an observed
            // category-local draw list; full recipe views remain owned by JEI.
            for (Tree member : owner.tree().getMembers()) if (member instanceof MethodTree method) {
                for (var param : method.getParameters()) {
                    if (is(owner.symbol(param).asType(), API + "gui.ingredient.IRecipeSlotsView"))
                        protectValue(param);
                }
            }
            imports();
            entry();
            bridge();
        }
        Plan link() {
            common();
            var supply = callback("setIngredients", payload, ROWS);
            collect(supply);
            var layout = callback("setRecipe", LAYOUT, payload, ROWS);
            protect(owner, layout);
            var params = layout.getParameters();
            protectValue(params.get(0));
            protectValue(params.get(2));
            var body = new ArrayList<StatementTree>(layout.getBody().getStatements());
            need(body.size() >= 5 && body.get(0) instanceof VariableTree, "No direct item group local");
            var local = (VariableTree)body.get(0);
            var group = variable(local);
            need(is(group.asType(), GROUP), "Not a native item group");
            protectValue(local);
            directValue(receiver(call(local.getInitializer()), LAYOUT, "getItemStacks", 0), owner.symbol(params.get(0)));
            var contract = slots(layout, body, owner.symbol(params.get(2)), group);
            close();

            edit(owner, owner.start(layout), owner.start(layout.getBody()), "@Override public void setRecipe(" +
                BUILDER + " " + PUBLISH + ", " + owner.text(params.get(1)) + ", " + FOCUS + " " + FOCUSES + ") ");
            String nl = indent(owner.start(local));
            edit(owner, owner.start(local), owner.end(local), "final var " + contract.rows + " = new " + STORAGE +
                "();" + nl + "this." + COLLECT + "(" + contract.recipe + ", " + contract.rows + ");" + nl +
                "final var " + contract.group + " = new " + RUNTIME + "(" + PUBLISH + ", this." + DRAW + ");");
            var first = body.get(1);
            edit(owner, owner.start(first), owner.end(first), owner.text(first) + indent(owner.start(first)) +
                "if (" + contract.group + ".publishIfIndexing(" + contract.rows + ")) return;");
            return new Plan(live, contract, List.copyOf(regions), List.copyOf(edits));
        }

        private Element fresh(StatementTree local, String role, int arity) {
            need(local instanceof VariableTree v && v.getInitializer() instanceof NewClassTree n &&
                n.getClassBody() == null && n.getArguments().size() == arity &&
                owner.symbol(n) instanceof ExecutableElement e && e.getKind() == ElementKind.CONSTRUCTOR &&
                qn(e.getEnclosingElement()).equals(role) && owner.unit().trees().getPath(e) == null &&
                is(owner.symbol(v).asType(), role), "Runtime constructor did not bind to its pinned role");
            protectValue((VariableTree)local);
            return owner.symbol(local);
        }
        void rebind(Contract old) {
            common();
            var supply = owner.method(COLLECT);
            var m = (ExecutableElement)owner.symbol(supply);
            need(m.getModifiers().equals(Set.of(Modifier.PRIVATE)) && m.getParameters().size() == 2 &&
                is(m.getParameters().get(0).asType(), payload) && is(m.getParameters().get(1).asType(), STORAGE),
                "Changed payload on the original collector");
            collect(supply);
            var layout = callback("setRecipe", BUILDER, payload, FOCUS);
            var params = layout.getParameters();
            protectValue(params.get(0));
            protectValue(params.get(2));
            var body = new ArrayList<StatementTree>(layout.getBody().getStatements());
            need(body.size() >= 8, "Missing linked callback and dispatch");
            var rows = fresh(body.get(0), STORAGE, 0);
            var invoke = call(body.get(1));
            need(owner.symbol(invoke).equals(m) && invoke.getArguments().size() == 2,
                "Missing direct recipe collector");
            allowed.add(invoke);
            directValue(invoke.getArguments().get(0), owner.symbol(params.get(1)));
            directValue(invoke.getArguments().get(1), rows);
            var group = fresh(body.get(2), RUNTIME, 2);
            var init = (NewClassTree)((VariableTree)body.get(2)).getInitializer();
            directValue(init.getArguments().get(0), owner.symbol(params.get(0)));
            need(owner.symbol(init.getArguments().get(1)) instanceof VariableElement f &&
                f.getSimpleName().contentEquals(DRAW) && f.getEnclosingElement().equals(owner.element()),
                "Changed item renderer owner");
            need(body.get(4) instanceof IfTree test && test.getThenStatement() instanceof ReturnTree r &&
                r.getExpression() == null && test.getElseStatement() == null &&
                test.getCondition() instanceof ParenthesizedTree, "Missing indexing boundary");
            var gate = call(((ParenthesizedTree)((IfTree)body.get(4)).getCondition()).getExpression());
            directValue(receiver(gate, RUNTIME, "publishIfIndexing", 1), group);
            directValue(gate.getArguments().get(0), rows);
            body.remove(4);
            body.subList(0,2).clear();
            need(old.equals(slots(layout, body, rows, group)), "Layout slot contract changed");
            close();
        }
    }
}
