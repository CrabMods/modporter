package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

/**
 * A fresh stock ItemStack passed to an internal category by a direct JEI registration.
 * The operator selects the stock JEI ingredient-registration and publication boundary.
 * This does not infer a custom helper, a custom renderer, or the contents of a layout.
 */
final class TypedJeiDrawable {
    private TypedJeiDrawable() {}
    private static final String JEI = "mezz.jei.api.";
    private static final String GUI = JEI + "helpers.IGuiHelper";
    private static final String HELPERS = JEI + "helpers.IJeiHelpers";
    private static final String DRAWABLE = JEI + "gui.drawable.IDrawable";
    private static final String REG = JEI + "registration.IRecipeCategoryRegistration";
    private static final String PLUGIN = JEI + "IModPlugin";
    private static final String CATEGORY = JEI + "recipe.category.IRecipeCategory";
    private static final String TOKEN = JEI + "constants.VanillaTypes";
    private static final String INGREDIENT = JEI + "ingredients.IIngredientType";
    private static final String SUBTYPES = JEI + "ingredients.IIngredientTypeWithSubtypes";
    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String ITEM = "net.minecraft.world.item.Item";
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String LIKE = "net.minecraft.world.level.ItemLike";
    private static final String HOLDER = "net.minecraftforge.registries.RegistryObject";
    private static final String LOCAL = "modporter$drawableStack";

    record Edit(String file, String sha, String original, int line, int start, int end, String replacement) {}
    record Binding(String path, String category, String field, String helper, String source,
                   String owner, String member, String argument, String plugin) {}
    record Plan(List<Binding> bindings, List<Edit> edits) {
        void verify(List<HistoricJavaAttribution.Unit> units) {
            verify(units, false);
        }
        void verify(List<HistoricJavaAttribution.Unit> units, boolean itemLayout) {
            Set<String> owners = new TreeSet<>();
            for (var b : bindings) owners.add(b.category);
            var rebound = inspect(units, owners, true, itemLayout);
            check(bindings.equals(rebound.bindings) && rebound.edits.isEmpty(),
                "Changed item, helper, field, or publication after drawable migration");
        }
    }
    private static void check(boolean ok, String why) {
        if (!ok) throw new IllegalArgumentException(why);
    }
    private static String name(Element element) {
        return element instanceof TypeElement t ? t.getQualifiedName().toString() : "";
    }
    private static boolean is(TypeMirror mirror, String owner) {
        return mirror != null && mirror.getKind() == TypeKind.DECLARED &&
            mirror instanceof DeclaredType t && name(t.asElement()).equals(owner);
    }
    private static String declaring(Element e) {
        return e == null ? "" : name(e.getEnclosingElement());
    }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units, Set<String> owners, boolean edited) {
        return inspect(units, owners, edited, false);
    }
    private static Plan inspect(List<HistoricJavaAttribution.Unit> units, Set<String> owners, boolean edited,
                                boolean itemLayout) {
        check(!itemLayout || edited, "A layout provider is only valid in the final target graph");
        var entries = new TreeMap<String, String>();
        var kinds = new TreeMap<String, Proof>();
        for (var u : units) {
            new TreePathScanner<Void,Void>() {
                final Proof p = new Proof(u);
                @Override public Void visitClass(ClassTree t, Void v) {
                    String key = name(u.trees().getElement(getCurrentPath()));
                    if (owners.contains(key)) {
                        check(kinds.put(key, new Proof(u, t, key)) == null, "Duplicate drawable category");
                    }
                    return super.visitClass(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t, Void v) {
                    String key = declaring(u.trees().getElement(getCurrentPath()));
                    if (owners.contains(key)) {
                        String plugin = p.entry(t, getCurrentPath(), itemLayout);
                        check(entries.put(key, plugin) == null, "Multiple category constructions");
                    }
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t, Void v) {
                    var e = u.trees().getElement(getCurrentPath());
                    check(!owners.contains(declaring(e)) || e.getKind() != ElementKind.CONSTRUCTOR,
                        "Category constructor escapes");
                    check(!t.getName().contentEquals("registerCategories") &&
                        !t.getName().contentEquals("createDrawableIngredient"), "Drawable or registration method reference");
                    return super.visitMemberReference(t,v);
                }
                @Override public Void visitMethod(MethodTree t, Void v) {
                    check(!t.getName().contentEquals("registerIngredients"),
                        "Authored ingredient registration is not the stock publisher");
                    return super.visitMethod(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t, Void v) {
                    var n = t.getMethodSelect() instanceof MemberSelectTree m
                        ? m.getIdentifier() : ((IdentifierTree)t.getMethodSelect()).getName();
                    check(!n.contentEquals("registerCategories"), "Additional registration caller");
                    if (n.contentEquals("createDrawableIngredient")) {
                        TreePath at = getCurrentPath();
                        while (at != null && !(at.getLeaf() instanceof ClassTree)) at = at.getParentPath();
                        String category = at == null ? "" : name(u.trees().getElement(at));
                        check(kinds.containsKey(category) && kinds.get(category).only == null,
                            "Expected one direct drawable call in the owned category");
                        kinds.get(category).only = t;
                    }
                    return super.visitMethodInvocation(t,v);
                }
            }.scan(u.tree(),null);
        }
        var bindings = new ArrayList<Binding>();
        var edits = new ArrayList<Edit>();
        check(kinds.keySet().equals(owners), "Missing verified category");
        for (var e : kinds.entrySet()) {
            var proof = e.getValue();
            if (proof.only == null) continue;
            check(entries.containsKey(e.getKey()), "No direct JEI category publication");
            bindings.add(proof.verify(entries.get(e.getKey()), edited, edits, itemLayout));
        }
        check(!bindings.isEmpty(), "No attributable category drawable");
        return new Plan(List.copyOf(bindings), List.copyOf(edits));
    }

    record Stack(String source,String owner,String member,String argument) {}
    static Stack inspectStack(HistoricJavaAttribution.Unit u,ExpressionTree value) {
        return new Proof(u).stack(value);
    }

    private static final class Proof {
        final HistoricJavaAttribution.Unit u;
        final ClassTree category;
        final String owner;
        MethodInvocationTree only;
        Proof(HistoricJavaAttribution.Unit u) { this(u,null,""); }
        Proof(HistoricJavaAttribution.Unit u, ClassTree c, String owner) {
            this.u = u; this.category = c; this.owner = owner;
        }
        TreePath path(Tree tree) {
            return Objects.requireNonNull(TreePath.getPath(u.tree(),tree),"Missing Java source path");
        }
        Element symbol(Tree tree) { return u.trees().getElement(path(tree)); }
        TypeMirror type(Tree tree) { return u.trees().getTypeMirror(path(tree)); }
        int start(Tree t) { return Math.toIntExact(u.trees().getSourcePositions().getStartPosition(u.tree(), t)); }
        int end(Tree t) { return Math.toIntExact(u.trees().getSourcePositions().getEndPosition(u.tree(), t)); }
        String raw(Tree tree) {
            int a = start(tree), b = end(tree);
            check(a >= 0 && b > a && b <= u.source().length(), "Missing drawable source text");
            return u.source().substring(a,b);
        }
        boolean external(Element e, String role) {
            return e != null && name(e).equals(role) && u.trees().getPath(e) == null;
        }
        ExecutableElement method(Tree t, String host, String slot, int n) {
            check(symbol(t) instanceof ExecutableElement m && external(m.getEnclosingElement(),host) &&
                m.getSimpleName().contentEquals(slot) && !m.getModifiers().contains(Modifier.STATIC) &&
                m.getParameters().size() == n && u.trees().getPath(m) == null, "Unverified " + host + "." + slot);
            return (ExecutableElement)symbol(t);
        }
        boolean overrides(ExecutableElement m, TypeElement host, String role) {
            var base = u.elements().getTypeElement(role);
            return external(base,role) && base.getEnclosedElements().stream()
                .anyMatch(e -> e instanceof ExecutableElement api && u.elements().overrides(m,api,host));
        }
        ExpressionTree receiver(MethodInvocationTree call, String role, String slot, int count) {
            check(call.getMethodSelect() instanceof MemberSelectTree &&
                call.getArguments().size() == count && call.getTypeArguments().isEmpty(), "Non-direct call to " + slot);
            method(call, role, slot, count);
            var recv = ((MemberSelectTree)call.getMethodSelect()).getExpression();
            check(is(type(recv),role),"Unproved receiver: " + role);
            return recv;
        }
        String entry(NewClassTree t, TreePath constructorPath, boolean itemLayout) {
            check(t.getClassBody() == null && t.getEnclosingExpression() == null && t.getTypeArguments().isEmpty() &&
                t.getArguments().size()==1 && t.getArguments().get(0) instanceof MethodInvocationTree,
                "Indirect category construction");
            var gui = (MethodInvocationTree)t.getArguments().get(0);
            ExpressionTree helpers = itemLayout ? gui : receiver(gui,HELPERS,"getGuiHelper",0);
            check(helpers instanceof MethodInvocationTree && is(type(gui),itemLayout ? HELPERS : GUI),"Unproved helper argument");
            var origin = receiver((MethodInvocationTree)helpers,REG,"getJeiHelpers",0);
            var at = constructorPath.getParentPath();
            check(at.getLeaf() instanceof MethodInvocationTree add && add.getArguments().size()==1 &&
                add.getArguments().get(0)==t && method(add,REG,"addRecipeCategories",1).isVarArgs(),
                "Category must be passed directly to the registration");
            var r = receiver((MethodInvocationTree)at.getLeaf(),REG,"addRecipeCategories",1);
            at = at.getParentPath();
            check(at.getLeaf() instanceof ExpressionStatementTree && at.getParentPath().getLeaf() instanceof BlockTree b &&
                b.getStatements().size()==1 && at.getParentPath().getParentPath().getLeaf() instanceof MethodTree,
                "Registration must be the sole callback statement");
            var callback = (MethodTree)at.getParentPath().getParentPath().getLeaf();
            check(symbol(callback) instanceof ExecutableElement m && m.getSimpleName().contentEquals("registerCategories") &&
                m.getParameters().size()==1 && is(m.getParameters().get(0).asType(),REG) && origin instanceof IdentifierTree &&
                r instanceof IdentifierTree && m.getParameters().get(0).equals(symbol(origin)) && symbol(r).equals(symbol(origin)),
                "Helper and registration must be the same callback parameter");
            var m = (ExecutableElement)symbol(callback);
            var plugin = (TypeElement)m.getEnclosingElement();
            check(plugin.getNestingKind()==NestingKind.TOP_LEVEL && plugin.getModifiers().contains(Modifier.PUBLIC) &&
                plugin.getKind()==ElementKind.CLASS && is(plugin.getSuperclass(),"java.lang.Object") &&
                !plugin.getModifiers().contains(Modifier.ABSTRACT) && plugin.getInterfaces().size()==1 &&
                is(plugin.getInterfaces().get(0),PLUGIN) && overrides(m,plugin,PLUGIN) &&
                plugin.getAnnotationMirrors().stream().anyMatch(a -> external(a.getAnnotationType().asElement(),JEI+"JeiPlugin")),
                "Expected a direct stock JEI plugin callback");
            return name(plugin);
        }

        Stack stack(ExpressionTree value) {
            check(value instanceof NewClassTree stack && stack.getClassBody()==null && stack.getTypeArguments().isEmpty() &&
                stack.getEnclosingExpression()==null && stack.getArguments().size()==1 && is(type(stack),STACK) &&
                is(method(stack,STACK,"<init>",1).getParameters().get(0).asType(),LIKE),
                "Only a fresh stock ItemStack(ItemLike) can be typed");
            var payload=((NewClassTree)value).getArguments().get(0);
            ExpressionTree ref=payload;
            boolean registry=payload instanceof MethodInvocationTree;
            if (registry) ref=receiver((MethodInvocationTree)payload,HOLDER,"get",0);
            check(ref instanceof MemberSelectTree q && symbol(q.getExpression()) instanceof TypeElement qualifier &&
                symbol(ref) instanceof VariableElement field && field.getKind()==ElementKind.FIELD &&
                field.getModifiers().contains(Modifier.STATIC) && field.getEnclosingElement().equals(qualifier) &&
                (is(type(payload),BLOCK) || is(type(payload),ITEM)), "Expected a qualified stock item or a typed registry read");
            var field=(VariableElement)symbol(ref);
            String sourceOwner=declaring(field);
            if (registry) {
                check(field.asType() instanceof DeclaredType d && is(d,HOLDER) &&
                    d.getTypeArguments().size()==1 && u.types().isSameType(d.getTypeArguments().get(0),type(payload)) &&
                    u.trees().getPath(field)!=null, "Unproven registry value or erased stack owner");
            } else {
                check((external(field.getEnclosingElement(),"net.minecraft.world.item.Items") && is(type(payload),ITEM) ||
                       external(field.getEnclosingElement(),"net.minecraft.world.level.block.Blocks") && is(type(payload),BLOCK)) &&
                    field.getModifiers().contains(Modifier.FINAL), "Unverified item constant");
            }
            return new Stack(raw(value),sourceOwner,field.getSimpleName().toString(),type(payload).toString());
        }

        Binding verify(String entry, boolean edited, List<Edit> edits, boolean itemLayout) {
            var categoryType = (TypeElement)symbol(category);
            check(categoryType.getNestingKind() == NestingKind.TOP_LEVEL &&
                !categoryType.getModifiers().contains(Modifier.PUBLIC) &&
                categoryType.getInterfaces().size()==1 && is(categoryType.getInterfaces().get(0),CATEGORY) &&
                categoryType.getEnclosedElements().stream().filter(e -> e.getKind()==ElementKind.CONSTRUCTOR).count()==1,
                "Only a package-owned category with one constructor can bind the helper");
            var gui = receiver(only,GUI,"createDrawableIngredient",edited ? 2 : 1);
            var slot = (ExecutableElement)symbol(only);
            check(gui instanceof IdentifierTree && slot.getTypeParameters().size()==1 &&
                slot.getParameters().get(edited ? 1 : 0).asType().getKind()==TypeKind.TYPEVAR &&
                is(slot.getReturnType(),DRAWABLE) && is(type(only),DRAWABLE), "Changed JEI drawable signature");
            var assignPath=path(only).getParentPath();
            check(assignPath.getLeaf() instanceof AssignmentTree assign && assign.getExpression()==only &&
                assign.getVariable() instanceof MemberSelectTree lhs && lhs.getExpression() instanceof IdentifierTree id &&
                id.getName().contentEquals("this") && assignPath.getParentPath().getLeaf() instanceof ExpressionStatementTree,
                "Only direct assignment of this category's icon is supported");
            var left=((AssignmentTree)assignPath.getLeaf()).getVariable();
            check(symbol(left) instanceof VariableElement field && field.getKind()==ElementKind.FIELD &&
                field.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.FINAL)) &&
                is(field.asType(),DRAWABLE) && field.getEnclosingElement().equals(categoryType),
                "The drawable must initialize a private final stock IDrawable");
            var icon=(VariableElement)symbol(left);
            var readers = category.getMembers().stream().filter(x -> x instanceof MethodTree m &&
                m.getName().contentEquals("getIcon")).toList();
            check(readers.size()==1 && readers.get(0) instanceof MethodTree getter && getter.getBody()!=null &&
                getter.getBody().getStatements().size()==1 && getter.getBody().getStatements().get(0) instanceof ReturnTree ret &&
                ret.getExpression()!=null && icon.equals(symbol(ret.getExpression())) &&
                (ret.getExpression() instanceof IdentifierTree ||
                    ret.getExpression() instanceof MemberSelectTree m && m.getExpression() instanceof IdentifierTree qualifier &&
                    qualifier.getName().contentEquals("this")) &&
                overrides((ExecutableElement)symbol(getter),categoryType,CATEGORY), "Unproved icon getter");
            var statement=assignPath.getParentPath().getLeaf();
            var blockPath=assignPath.getParentPath().getParentPath();
            ExpressionTree value;
            if (edited) {
                var token=only.getArguments().get(0);
                check(is(slot.getParameters().get(0).asType(),INGREDIENT) &&
                    token instanceof MemberSelectTree access && external(symbol(access.getExpression()),TOKEN) &&
                    symbol(token) instanceof VariableElement f && external(f.getEnclosingElement(),TOKEN) &&
                    f.getSimpleName().contentEquals("ITEM_STACK") &&
                    f.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL,Modifier.PUBLIC)) &&
                    is(f.asType(),SUBTYPES) && f.asType() instanceof DeclaredType sub &&
                    sub.getTypeArguments().size()==2 && is(sub.getTypeArguments().get(0),ITEM) &&
                    is(sub.getTypeArguments().get(1),STACK), "The token does not bind to stock VanillaTypes.ITEM_STACK");
                check(blockPath.getLeaf() instanceof BlockTree block && block.getStatements().size()==2 &&
                    block.getStatements().get(0) instanceof VariableTree local &&
                    local.getName().contentEquals(LOCAL) && local.getModifiers().getFlags().equals(Set.of(Modifier.FINAL)) &&
                    only.getArguments().get(1) instanceof IdentifierTree id && symbol(local).equals(symbol(id)) &&
                    is(type(id),STACK) && block.getStatements().get(1)==statement,
                    "Stack must be constructed once before the type token is read");
                value=((VariableTree)((BlockTree)blockPath.getLeaf()).getStatements().get(0)).getInitializer();
                blockPath=blockPath.getParentPath();
            } else value=only.getArguments().get(0);
            check(blockPath.getLeaf() instanceof BlockTree block && blockPath.getParentPath().getLeaf() instanceof MethodTree method &&
                block==method.getBody() && symbol(method) instanceof ExecutableElement init &&
                init.getKind()==ElementKind.CONSTRUCTOR && init.getEnclosingElement().equals(categoryType) &&
                init.getParameters().size()==1 &&
                (itemLayout ? is(init.getParameters().get(0).asType(),HELPERS) &&
                    block.getStatements().size()>=2 && block.getStatements().get(1) instanceof VariableTree local &&
                    symbol(local).equals(symbol(gui)) && local.getInitializer() instanceof MethodInvocationTree call &&
                    init.getParameters().get(0).equals(symbol(receiver(call,HELPERS,"getGuiHelper",0)))
                    : init.getParameters().get(0).equals(symbol(gui))),
                "Receiver must come directly from the verified constructor helper");
            var ctor=(MethodTree)blockPath.getParentPath().getLeaf();
            new TreePathScanner<Void,Void>() {
                @Override public Void visitAssignment(AssignmentTree t,Void unused) {
                    check(!symbol(gui).equals(symbol(t.getVariable())), "The GUI helper parameter was reassigned");
                    return super.visitAssignment(t,unused);
                }
            }.scan(path(ctor),null);

            var item=stack(value);
            if (!edited) {
                String input=u.source();
                int a=start(statement),b=end(statement),l=start(value),r=end(value);
                check(0<=a && a<l && l<r && r<b && b<=input.length() && input.charAt(b-1)==';' &&
                    !raw(ctor).contains(LOCAL),"Unstable drawable spans or colliding local");
                // Neither 'this' nor an unmodified parameter read performs a call. Do not hoist
                // the token lookup before the potentially throwing or mutable registry read.
                String next="{ final var "+LOCAL+" = "+raw(value)+"; "+input.substring(a,l)+
                    TOKEN+".ITEM_STACK, "+LOCAL+input.substring(r,b)+" }";
                edits.add(new Edit(u.relativePath(),u.sourceSha(),input,
                    (int)u.tree().getLineMap().getLineNumber(a),a,b,next));
            }
            return new Binding(u.relativePath(),owner,icon.getSimpleName().toString(),symbol(gui).getSimpleName().toString(),
                item.source(),item.owner(),item.member(),item.argument(),entry);
        }
    }
}

