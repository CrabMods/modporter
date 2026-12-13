package com.modporter.rules.forge1182to1192;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import java.util.*;

import static com.modporter.rules.forge1182to1192.ForgeRegistryFieldRenamesKt.javaLookupKey;

/**
 * Negative evidence only. 43.x asks providers for names when it constructs its per-provider
 * cache, before 40.x would ask. An authored getter can mutate state used by run().
 * Ambiguous simple names can prevent a rewrite, but never prove a native binding.
 */
final class DataProviderNameRisk {
    private static final Set<String> ROOTS = Set.of(
        "net.minecraft.data.DataProvider",
        "net.minecraft.data.advancements.AdvancementProvider",
        "net.minecraft.data.info.BlockListReport", "net.minecraft.data.info.CommandsReport",
        "net.minecraft.data.info.RegistryDumpReport", "net.minecraft.data.info.WorldgenRegistryDumpReport",
        "net.minecraft.data.loot.LootTableProvider", "net.minecraft.data.models.ModelProvider",
        "net.minecraft.data.recipes.RecipeProvider",
        "net.minecraft.data.structures.SnbtToNbt", "net.minecraft.data.structures.NbtToSnbt",
        "net.minecraft.data.tags.TagsProvider", "net.minecraft.data.tags.BiomeTagsProvider",
        "net.minecraft.data.tags.BlockTagsProvider", "net.minecraft.data.tags.EntityTypeTagsProvider",
        "net.minecraft.data.tags.ConfiguredStructureTagsProvider", "net.minecraft.data.tags.ItemTagsProvider",
        "net.minecraft.data.tags.FluidTagsProvider", "net.minecraft.data.tags.GameEventTagsProvider",
        "net.minecraftforge.client.model.generators.BlockModelProvider",
        "net.minecraftforge.client.model.generators.BlockStateProvider",
        "net.minecraftforge.client.model.generators.ItemModelProvider",
        "net.minecraftforge.client.model.generators.ModelProvider",
        "net.minecraftforge.common.data.GlobalLootModifierProvider",
        "net.minecraftforge.common.data.LanguageProvider",
        "net.minecraftforge.common.data.ForgeRegistryTagsProvider",
        "net.minecraftforge.common.data.SoundDefinitionsProvider"
    );

    // The exemption for a known fresh provider uses only the original spellings.
    // Java-equivalent spellings can expose more risk but must never create an exemption.
    private final Lineage exact = new Lineage(false);
    private final Lineage possible = new Lineage(true);
    private final Set<String> effects = new HashSet<>();
    private int anonymous;
    private boolean frozen, ambiguousProvider;

    void collect(CompilationUnit unit) {
        if (frozen) throw new IllegalStateException("Provider name inventory already closed");
        unit.walk(node -> {
            if (!(node instanceof TypeDeclaration<?> type)) return;
            var bases = new ArrayList<ClassOrInterfaceType>();
            if (type instanceof ClassOrInterfaceDeclaration c) {
                bases.addAll(c.getExtendedTypes());
                bases.addAll(c.getImplementedTypes());
            } else if (type instanceof EnumDeclaration e) bases.addAll(e.getImplementedTypes());
            else if (type instanceof RecordDeclaration r) bases.addAll(r.getImplementedTypes());
            var owner = type.getNameAsString();
            for (var base : bases) edge(unit, owner, base);
            for (var member : type.getMembers()) if (observable(member)) effects.add(javaLookupKey(owner));
            // A constant can override a literal enum implementation. JavaParser stores
            // those bodies on the constants, not in the enum's ordinary members.
            if (type instanceof EnumDeclaration e)
                for (var value : e.getEntries())
                    if (value.getClassBody().stream().anyMatch(DataProviderNameRisk::observable))
                        effects.add(javaLookupKey(owner));
        });
        for (var site : unit.findAll(ObjectCreationExpr.class)) {
            if (site.getAnonymousClassBody().isEmpty()) continue;
            String name = "#anonymous:" + anonymous++;
            edge(unit, name, site.getType());
            if (site.getAnonymousClassBody().orElseThrow().stream().anyMatch(DataProviderNameRisk::observable))
                effects.add(name);
        }
    }

    private void edge(CompilationUnit unit, String owner, ClassOrInterfaceType base) {
        exact.edge(unit, owner, base);
        possible.edge(unit, owner, base);
    }

    private static final class Lineage {
        private final Map<String, Set<String>> children = new HashMap<>();
        private final Set<String> providers = new HashSet<>();
        private final boolean aliases;

        private Lineage(boolean aliases) {
            this.aliases = aliases;
        }

        private String key(String spelling) {
            return aliases ? javaLookupKey(spelling) : spelling;
        }

        private void edge(CompilationUnit unit, String owner, ClassOrInterfaceType base) {
            String name = key(base.getNameWithScope());
            children.computeIfAbsent(key(base.getNameAsString()), k -> new HashSet<>()).add(key(owner));
            if (ROOTS.contains(name) || unit.getImports().stream().anyMatch(imp ->
                    !imp.isStatic() && (imp.isAsterisk() ? ROOTS.contains(key(imp.getNameAsString()) + "." + name)
                        : ROOTS.contains(key(imp.getNameAsString())) && key(imp.getName().getIdentifier()).equals(name))))
                providers.add(key(owner));
        }

        private void inherit(Set<String> names) {
            var queue = new ArrayDeque<>(names);
            while (!queue.isEmpty())
                for (var child : children.getOrDefault(queue.removeFirst(), Set.of()))
                    if (names.add(child)) queue.addLast(child);
        }
    }

    private static boolean observable(Object member) {
        if (!(member instanceof MethodDeclaration m) || m.isStatic() || m.isPrivate() ||
            !javaLookupKey(m.getNameAsString()).equals("getName") || !m.getParameters().isEmpty()) return false;
        if (m.isSynchronized() || m.isNative()) return true;
        if (m.getBody().isEmpty()) return false;
        var statements = m.getBody().orElseThrow().getStatements();
        return statements.size() != 1 || !statements.get(0).isReturnStmt() ||
               !statements.get(0).asReturnStmt().getExpression().filter(x -> x.isStringLiteralExpr()).isPresent();
    }

    /** Hold the scheduling file as a unit; never leave a half-converted provider group or event import. */
    boolean holds(CompilationUnit unit) {
        if (!frozen) {
            exact.inherit(exact.providers);
            possible.inherit(possible.providers);
            possible.inherit(effects);
            ambiguousProvider = !Collections.disjoint(effects, possible.providers);
            frozen = true;
        }
        if (effects.isEmpty()) return false;
        var candidates = new HashSet<String>();
        for (var p : unit.findAll(Parameter.class))
            if (p.getType().isClassOrInterfaceType() &&
                javaLookupKey(p.getType().asClassOrInterfaceType().getNameAsString()).equals("DataGenerator"))
                candidates.add(javaLookupKey(p.getNameAsString()));
        for (var local : unit.findAll(VariableDeclarator.class))
            if (local.getInitializer().orElse(null) instanceof MethodCallExpr m &&
                javaLookupKey(m.getNameAsString()).equals("getGenerator") && m.getArguments().isEmpty())
                candidates.add(javaLookupKey(local.getNameAsString()));
        for (var call : unit.findAll(MethodCallExpr.class)) {
            if (!javaLookupKey(call.getNameAsString()).equals("addProvider") || call.getArguments().size() != 1) continue;
            var scope = call.getScope().orElse(null);
            if (!(scope instanceof NameExpr id && candidates.contains(javaLookupKey(id.getNameAsString()))) &&
                !(scope instanceof MethodCallExpr get && javaLookupKey(get.getNameAsString()).equals("getGenerator"))) continue;
            var arg = call.getArgument(0);
            while (arg.isEnclosedExpr()) arg = arg.asEnclosedExpr().getInner();
            if (arg instanceof ObjectCreationExpr creation) {
                String name = creation.getType().getNameAsString();
                if (effects.contains(javaLookupKey(name)) || creation.getAnonymousClassBody().stream()
                    .flatMap(Collection::stream).anyMatch(DataProviderNameRisk::observable)) return true;
                if (exact.providers.contains(name)) continue;
            }
            // An alias, factory or escaped receiver cannot rule out the authored implementation.
            if (ambiguousProvider) return true;
        }
        return false;
    }
}

