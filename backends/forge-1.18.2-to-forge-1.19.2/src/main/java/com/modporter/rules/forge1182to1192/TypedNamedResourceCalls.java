package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import java.util.*;

/**
 * A cross-release subset of Java expressions, not a claim that unrelated APIs in the project
 * have already migrated. The whole source closure must compile on the admitted old platform
 * before and after. The target side proves the exact members independently from both SDKs.
 */
final class TypedNamedResourceCalls {
    private static final String RESOURCE = "net.minecraft.resources.ResourceLocation";

    record Edit(String path, String sha, String source, int line, int start, int end, String replacement, boolean sound) {}
    record Plan(List<TypedStaticResourceKey.Binding> keys, List<Edit> edits) {}

    static Plan inspect(List<HistoricJavaAttribution.Unit> units, Map<String,String> catalog) {
        var edits = new ArrayList<Edit>();
        var keys = new ArrayList<TypedStaticResourceKey.Binding>();
        for (var u : units) {
            String prefix = u.tree().getPackageName() + ".";
            for (var blocked : List.of("java.", "javax.", "net.minecraft.", "net.minecraftforge.", "com.mojang.",
                "mezz.jei.", "com.blamejared.", "org.openzen.")) {
                if (prefix.startsWith(blocked)) throw new IllegalArgumentException("Source shadows platform or vendor role");
            }
            var stock = TypedStockSoundName.inspect(u, catalog);
            if (!stock.holds().isEmpty()) throw new IllegalArgumentException(stock.holds().get(0).reason());
            for (var stockEdit : stock.candidates()) {
                int start = stockEdit.start(), end = stockEdit.end();
                if (!u.source().substring(start, end).equals(stockEdit.oldText()))
                    throw new IllegalArgumentException("Changed stock sound token");
                edits.add(new Edit(u.relativePath(), u.sourceSha(), u.source(),
                    (int)u.tree().getLineMap().getLineNumber(start), start, end, stockEdit.projectedName(), true));
            }
            new TreePathScanner<Void,Void>() {
                int ordinal;
                private void key(ExpressionTree tree) {
                    var edit = TypedStaticResourceKey.readExpression(u, tree, u.relativePath() + "/" + ordinal++);
                    if (edit == null) throw new IllegalArgumentException("Nonconstant or unverified namespace and path");
                    keys.add(edit.binding());
                    if (!edit.replacement().isEmpty()) edits.add(new Edit(u.relativePath(), edit.sha(), edit.original(),
                        edit.line(), edit.start(), edit.end(), edit.replacement(), false));
                }
                @Override public Void visitNewClass(NewClassTree tree, Void ignored) {
                    if (tree.getArguments().size() == 2 &&
                        u.trees().getTypeMirror(new TreePath(getCurrentPath(), tree.getIdentifier())) instanceof DeclaredType d &&
                        d.asElement() instanceof TypeElement type && type.getQualifiedName().contentEquals(RESOURCE)) key(tree);
                    return super.visitNewClass(tree, ignored);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree tree, Void ignored) {
                    if (tree.getArguments().size() == 2 &&
                        u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m &&
                        m.getSimpleName().contentEquals("fromNamespaceAndPath") &&
                        m.getEnclosingElement() instanceof TypeElement owner &&
                        owner.getQualifiedName().contentEquals(RESOURCE)) key(tree);
                    return super.visitMethodInvocation(tree, ignored);
                }
            }.scan(u.tree(), null);
        }
        keys.sort(Comparator.comparing(TypedStaticResourceKey.Binding::field));
        return new Plan(List.copyOf(keys), List.copyOf(edits));
    }
}
