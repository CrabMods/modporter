package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;

/** A cross-release member stage, not authority to infer or replace a legacy GUI layout. */
final class NamedJeiClaims {
    private NamedJeiClaims() {}
    record Contract(List<TypedJeiRecipeIdentity.Claim> categories, TypedJeiIngredientAlias.Plan ingredients,
                    Map<String,String> sources, Set<String> legacyLayouts) {}

    static Contract inspect(List<HistoricJavaAttribution.Unit> units, boolean edited) {
        var identities = TypedJeiRecipeIdentity.inspectHistoricalBridge(units, edited);
        if (!identities.refusals().isEmpty()) throw new IllegalArgumentException(identities.refusals().get(0).reason());
        var owners = new TreeSet<String>();
        var files = new TreeSet<String>();
        for (var c : identities.claims()) {
            check(owners.add(c.identity().owner()) && files.add(c.identity().path()), "Duplicate category owner");
        }
        var layouts = new TreeSet<String>();
        var sources = new TreeMap<String,String>();
        for (var u : units) {
            check(sources.put(u.relativePath(), u.source()) == null, "Repeated Java source");
            new TreePathScanner<Void,Void>() {
                @Override public Void visitClass(ClassTree t, Void ignored) {
                    check(u.trees().getElement(getCurrentPath()) instanceof TypeElement, "Unattributed source type");
                    var e = (TypeElement)u.trees().getElement(getCurrentPath());
                    if (e.getSuperclass() instanceof DeclaredType base && base.asElement() instanceof TypeElement parent)
                        check(!owners.contains(parent.getQualifiedName().toString()), "Authored category subclass");
                    return super.visitClass(t, ignored);
                }
                @Override public Void visitMethod(MethodTree t, Void ignored) {
                    if (t.getName().contentEquals("setRecipe") &&
                        u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m &&
                        m.getEnclosingElement() instanceof TypeElement owner && owners.contains(owner.getQualifiedName().toString()) &&
                        m.getParameters().size() == 3 && m.getParameters().get(0).asType() instanceof DeclaredType type &&
                        type.asElement() instanceof TypeElement api && api.getQualifiedName().contentEquals("mezz.jei.api.gui.IRecipeLayout"))
                        layouts.add(owner.getQualifiedName().toString());
                    return super.visitMethod(t, ignored);
                }
                private void checkUse() {
                    if (u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m &&
                        m.getEnclosingElement() instanceof TypeElement owner &&
                        owner.getQualifiedName().contentEquals("mezz.jei.api.recipe.category.IRecipeCategory") &&
                        Set.of("getUid","getRecipeClass").contains(m.getSimpleName().toString()))
                        throw new IllegalArgumentException("Retired getter used through the old category interface");
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t, Void ignored) {
                    checkUse(); return super.visitMethodInvocation(t, ignored);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t, Void ignored) {
                    checkUse(); return super.visitMemberReference(t, ignored);
                }
            }.scan(u.tree(), null);
        }
        var fields = TypedJeiIngredientAlias.inspect(units, edited, owners);
        if (!fields.holds().isEmpty()) throw new IllegalArgumentException(fields.holds().get(0).reason());
        for (var a : fields.edits())
            check(files.contains(a.file()), "Ingredient use outside the checked category cohort");
        return new Contract(identities.claims(), fields, Map.copyOf(sources), Set.copyOf(layouts));
    }

    static void verifyHistorical(Contract before, Contract after, Set<TypedJeiIngredientAlias.Position> expected) {
        check(before.categories().stream().map(TypedJeiRecipeIdentity.Claim::identity).toList().equals(
            after.categories().stream().map(TypedJeiRecipeIdentity.Claim::identity).toList()) &&
            before.legacyLayouts().equals(after.legacyLayouts()), "Category identity, callback or binding changed");
        check(after.ingredients().verified().containsAll(expected) && expected.size() == before.ingredients().edits().size() &&
            before.ingredients().bindings().equals(after.ingredients().bindings()), "Ingredient type, overload or binding changed");
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}

