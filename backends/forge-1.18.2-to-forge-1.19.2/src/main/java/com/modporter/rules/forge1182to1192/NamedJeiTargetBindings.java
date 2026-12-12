package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import javax.tools.*;

/**
 * An independent target-member check. It does not relax HistoricJavaAttribution, write source,
 * synthesize missing APIs, or treat an unrelated javac error as a successful compilation.
 */
final class NamedJeiTargetBindings {
    record Delta(String path, int start, int end, String text) {}
    private record Failure(String path, long position, String code, String message) {}
    private record Inspection(Map<Failure,Integer> errors, int count) {}
    private static final int ERRORS = 512;

    static int verify(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                      Map<String,HistoricJavaAttribution.Postimage> post,
                      Set<TypedJeiIngredientAlias.Position> expected) throws Exception {
        return verifyTogether(target,claim,spans,post,expected,null);
    }

    static int verifyPublishers(List<Path> target, TypedNativeInteraction.Bundle old,
                                Map<String,HistoricJavaAttribution.Postimage> post) throws Exception {
        var spans = old.edits().stream().map(e -> new Delta(e.path(),e.start(),e.end(),e.text())).toList();
        return verifyTogether(target,null,spans,post,Set.of(),old);
    }

    static int verifyTogether(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                              Map<String,HistoricJavaAttribution.Postimage> post,
                              Set<TypedJeiIngredientAlias.Position> expected,
                              TypedNativeInteraction.Bundle publishers) throws Exception {
        return verifyTogether(target,claim,spans,post,expected,publishers,null);
    }

    static int verifyTogether(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                              Map<String,HistoricJavaAttribution.Postimage> post,
                              Set<TypedJeiIngredientAlias.Position> expected,
                              TypedNativeInteraction.Bundle publishers,
                              TypedJeiDrawable.Plan drawables) throws Exception {
        return verifyTogether(target,claim,spans,post,expected,publishers,drawables,null);
    }

    static int verifyTogether(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                              Map<String,HistoricJavaAttribution.Postimage> post,
                              Set<TypedJeiIngredientAlias.Position> expected,
                              TypedNativeInteraction.Bundle publishers,
                              TypedJeiDrawable.Plan drawables, TypedScriptCompound.Plan scripts) throws Exception {
        return verifyTogether(target,claim,spans,post,expected,publishers,drawables,scripts,null);
    }

    static int verifyTogether(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                              Map<String,HistoricJavaAttribution.Postimage> post,
                              Set<TypedJeiIngredientAlias.Position> expected,
                              TypedNativeInteraction.Bundle publishers,
                              TypedJeiDrawable.Plan drawables, TypedScriptCompound.Plan scripts,
                              TypedRegisteredEntityName.Plan entityNames) throws Exception {
        return verifyTogether(target,claim,spans,post,expected,publishers,drawables,scripts,entityNames,null);
    }

    static int verifyTogether(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                              Map<String,HistoricJavaAttribution.Postimage> post,
                              Set<TypedJeiIngredientAlias.Position> expected,
                              TypedNativeInteraction.Bundle publishers,
                              TypedJeiDrawable.Plan drawables, TypedScriptCompound.Plan scripts,
                              TypedRegisteredEntityName.Plan entityNames, TypedJeiCatalyst.Plan catalyst) throws Exception {
        return verifyTogether(target,claim,spans,post,expected,publishers,drawables,scripts,entityNames,catalyst,null);
    }

    static int verifyTogether(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                              Map<String,HistoricJavaAttribution.Postimage> post,
                              Set<TypedJeiIngredientAlias.Position> expected,
                              TypedNativeInteraction.Bundle publishers,
                              TypedJeiDrawable.Plan drawables, TypedScriptCompound.Plan scripts,
                              TypedRegisteredEntityName.Plan entityNames, TypedJeiCatalyst.Plan catalyst,
                              TypedJeiLiveRecipes.Plan live) throws Exception {
        return verifyTogether(target,claim,spans,post,expected,publishers,drawables,scripts,entityNames,catalyst,live,null);
    }

    static int verifyTogether(List<Path> target, NamedJeiClaims.Contract claim, List<Delta> spans,
                              Map<String,HistoricJavaAttribution.Postimage> post,
                              Set<TypedJeiIngredientAlias.Position> expected,
                              TypedNativeInteraction.Bundle publishers,
                              TypedJeiDrawable.Plan drawables, TypedScriptCompound.Plan scripts,
                              TypedRegisteredEntityName.Plan entityNames, TypedJeiCatalyst.Plan catalyst,
                              TypedJeiLiveRecipes.Plan live, TypedJeiItemLayout.Plan layout) throws Exception {
        check(claim != null || publishers != null || scripts != null || entityNames != null, "No declared binding authority");
        if (drawables != null) {
            check(claim != null && !drawables.edits().isEmpty(), "Missing category for selected icon proof");
            var selected = new HashSet<>(spans);
            for (var d : drawables.edits())
                check(selected.contains(new Delta(d.file(),d.start(),d.end(),d.replacement())),
                    "Missing approved drawable edit");
        }
        if (catalyst != null) {
            var edit = catalyst.edit();
            check(claim != null && claim.categories().size()==1 &&
                claim.categories().get(0).identity().equals(catalyst.category()) &&
                drawables != null && drawables.bindings().equals(List.of(catalyst.icon())) &&
                edit != null && edit.original().equals(claim.sources().get(edit.file())) &&
                Collections.frequency(spans,new Delta(edit.file(),edit.start(),edit.end(),edit.replacement()))==1,
                "Missing or conflicting catalyst authority");
        }
        if (live != null) {
            var edit = live.edit();
            check(claim != null && catalyst != null && catalyst.equals(live.catalyst()) &&
                edit != null && edit.original().equals(claim.sources().get(edit.file())) &&
                Collections.frequency(spans,new Delta(edit.file(),edit.start(),edit.end(),edit.replacement()))==1,
                "Missing or conflicting published recipe authority");
        }
        if (layout != null) {
            check(live != null && live.equals(layout.live()) && !layout.edits().isEmpty(),
                "Missing published item layout authority");
            for (var d : layout.edits())
                check(d.original().equals(claim.sources().get(d.file())) &&
                    Collections.frequency(spans, new Delta(d.file(),d.start(),d.end(),d.replacement())) == 1,
                    "Missing or conflicting legacy layout edit");
        }
        var sources = claim != null ? claim.sources() : publishers != null ? publishers.sources()
            : scripts != null ? scripts.sources() : entityNames.sources();
        if (entityNames != null) {
            check(!entityNames.edits().isEmpty() && sources.equals(entityNames.sources()), "Missing entity identity authority");
            var selected = new HashSet<>(spans);
            check(selected.size()==spans.size(),"Repeated entity edit");
            for (var d : entityNames.edits())
                check(selected.contains(new Delta(d.path(),d.start(),d.end(),d.text())), "Missing entity identity edit");
        }
        if (scripts != null) {
            check(!scripts.edits().isEmpty() && sources.equals(scripts.sources()), "Missing script graph authority");
            var selected = new HashSet<>(spans);
            for (var d : scripts.edits())
                check(selected.contains(new Delta(d.path(),d.start(),d.end(),d.text())), "Missing approved script import");
        }
        if (publishers != null) {
            check(sources.equals(publishers.sources()), "Inconsistent staged compiler graphs");
            var selected = new HashSet<>(spans);
            check(selected.size() == spans.size(), "Repeated staged edit");
            for (var e : publishers.edits()) {
                check(selected.contains(new Delta(e.path(), e.start(), e.end(), e.text())),
                    "Missing publisher edit");
            }
        }
        var changes = new TreeMap<String,List<Delta>>();
        for (var d : spans) changes.computeIfAbsent(d.path(), x -> new ArrayList<>()).add(d);
        check(changes.keySet().equals(post.keySet()), "Incomplete member postimage");
        var after = new TreeMap<>(sources);
        for (var item : changes.entrySet()) {
            String old = sources.get(item.getKey());
            var next = post.get(item.getKey());
            check(old != null && TypedDictionaryProof.textSha(old).equals(next.originalSha()), "Unknown member preimage");
            var text = new StringBuilder();
            int pos = 0;
            item.getValue().sort(Comparator.comparingInt(Delta::start));
            for (var delta : item.getValue()) {
                check(delta.start() >= pos && delta.end() >= delta.start() && delta.end() <= old.length(), "Invalid member edit");
                text.append(old, pos, delta.start()).append(delta.text());
                pos = delta.end();
            }
            check(text.append(old, pos, old.length()).toString().equals(next.source()), "Mismatched staged member");
            after.put(item.getKey(), next.source());
        }
        var previous = read(target, sources, null, Set.of(), Map.of(),null,null,null,null,null,null,null);
        var current = read(target, after, claim, expected, changes, publishers, drawables, scripts, entityNames, catalyst, live, layout);
        for (var error : current.errors().entrySet()) {
            var key = error.getKey();
            check((publishers == null || !publishers.affected().contains(key.path())) &&
                (scripts == null || !scripts.protectedAt(key.path(), key.position())) &&
                (entityNames == null || !entityNames.protectedAt(key.path(), key.position())) &&
                (catalyst == null || !catalyst.protectedAt(key.path(), key.position())) &&
                (live == null || !live.protectedAt(key.path(), key.position())) &&
                (layout == null || !layout.protectedAt(key.path(), key.position())) &&
                error.getValue() <= previous.errors().getOrDefault(key, 0),
                "New target error "+key.code()+" in "+key.path()+" at original position "+key.position());
        }
        check(claim == null || current.count() == 0 || !claim.legacyLayouts().isEmpty(),
            "A modern category must already compile on the target");
        return current.count();
    }

    /** Only previously observed diagnostics outside every selected method may remain. */
    static int verifyBlockHolders(List<Path> cp, TypedBlockHolderLookup.Plan plan) throws Exception {
        var changes = new TreeMap<String,List<Delta>>();
        for (var r : plan.reads()) changes.computeIfAbsent(r.file(), ignored -> new ArrayList<>())
            .add(new Delta(r.file(), r.start(), r.end(), r.replacement()));
        var old = read(cp, plan.sources(), null, Set.of(), Map.of(), null,null,null,null,null,null,null);
        var next = read(cp, plan.staged(), null, Set.of(), changes, null,null,null,null,null,null,null,plan);
        var outstanding = new HashMap<>(old.errors());
        for (var site : plan.reads()) {
            var missing = outstanding.keySet().stream().filter(f ->
                f.path().equals(site.file()) && site.start() <= f.position() && f.position() < site.end() &&
                f.code().startsWith("compiler.err.cant.resolve") && f.message().contains("getRegistryName()")).toList();
            check(missing.size()==1 && outstanding.remove(missing.get(0))==1,
                "Expected one missing legacy getter at each block site");
        }
        check(outstanding.equals(next.errors()), "Unrelated target block diagnostics changed");
        for (var e : outstanding.keySet())
            check(plan.reads().stream().noneMatch(r -> r.protects(e.path(),e.position())),
                "Unresolved target diagnostic inside a selected block method");
        return next.count();
    }

    private static Inspection read(List<Path> cp, Map<String,String> sources, NamedJeiClaims.Contract claim,
                                   Set<TypedJeiIngredientAlias.Position> expected,
                                   Map<String,List<Delta>> changes, TypedNativeInteraction.Bundle schedule,
                                   TypedJeiDrawable.Plan drawables, TypedScriptCompound.Plan scripts,
                                   TypedRegisteredEntityName.Plan entityNames, TypedJeiCatalyst.Plan catalyst,
                                   TypedJeiLiveRecipes.Plan live, TypedJeiItemLayout.Plan layout) throws Exception {
        return read(cp, sources, claim, expected, changes, schedule, drawables, scripts, entityNames, catalyst, live, layout, null);
    }

    private static Inspection read(List<Path> cp, Map<String,String> sources, NamedJeiClaims.Contract claim,
                                   Set<TypedJeiIngredientAlias.Position> expected,
                                   Map<String,List<Delta>> changes, TypedNativeInteraction.Bundle schedule,
                                   TypedJeiDrawable.Plan drawables, TypedScriptCompound.Plan scripts,
                                   TypedRegisteredEntityName.Plan entityNames, TypedJeiCatalyst.Plan catalyst,
                                   TypedJeiLiveRecipes.Plan live, TypedJeiItemLayout.Plan layout,
                                   TypedBlockHolderLookup.Plan blocks) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        check(compiler != null, "Named category proof requires a full JDK");
        var errors = new DiagnosticCollector<JavaFileObject>();
        var inputs = new TreeMap<URI,Source>();
        for (var entry : sources.entrySet()) {
            var source = new Source(entry.getKey(), entry.getValue());
            check(inputs.put(source.toUri(),source) == null, "Conflicting named category source");
        }
        try (var fm = compiler.getStandardFileManager(errors, Locale.ROOT, StandardCharsets.UTF_8)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            var task = (JavacTask)compiler.getTask(null, fm, errors,
                List.of("--release", "17", "-proc:none", "-implicit:none", "-Xmaxerrs", Integer.toString(ERRORS)),
                null, inputs.values());
            var parsed = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(parsed::add);
            task.analyze();
            check(parsed.size() == sources.size(), "Unparsed category source");
            if (claim != null || schedule != null || scripts != null || entityNames != null || blocks != null) {
                var units = new ArrayList<HistoricJavaAttribution.Unit>();
                for (var tree : parsed) {
                    var src = inputs.get(tree.getSourceFile().toUri());
                    check(src != null, "Unverified source during member attribution");
                    units.add(new HistoricJavaAttribution.Unit(tree, Trees.instance(task), task.getTypes(), task.getElements(),
                        src.relative, TypedDictionaryProof.textSha(src.text), src.text));
                }
                if (blocks != null) blocks.verify(units);
                if (schedule != null) schedule.verify(units);
                if (scripts != null) scripts.verify(units);
                if (entityNames != null) entityNames.verify(units);
                if (claim != null) {
                    TypedJeiRecipeIdentity.verifyNamedMembers(units, claim.categories());
                    if (drawables != null) drawables.verify(units, layout != null);
                    if (catalyst != null) catalyst.verify(units);
                    if (live != null) live.verify(units);
                    if (layout != null) layout.verify(units);
                    var aliases = TypedJeiIngredientAlias.inspectFieldBindings(units);
                    check(aliases.holds().isEmpty() && aliases.verified().containsAll(expected) &&
                        expected.size() == claim.ingredients().edits().size(), "Unbound JEI 11 ingredient cast or holder");
                }
            }
            var observed = new HashMap<Failure,Integer>();
            int count = 0;
            for (var diagnostic : errors.getDiagnostics()) {
                if (diagnostic.getKind() != Diagnostic.Kind.ERROR) continue;
                check(++count < ERRORS && diagnostic.getSource() != null && diagnostic.getPosition() >= 0,
                    "Target errors exceed the attributable member proof");
                var file = inputs.get(diagnostic.getSource().toUri());
                check(file != null && diagnostic.getPosition() <= file.text.length(), "Nonlocal target failure");
                long original = diagnostic.getPosition();
                for (var d : changes.getOrDefault(file.relative,List.of())) {
                    if (original < d.start()) break;
                    check(original >= (long)d.start()+d.text().length(), "Target diagnostic at a generated member");
                    original += (long)d.end() - d.start() - d.text().length();
                }
                observed.merge(new Failure(file.relative, original, diagnostic.getCode(), diagnostic.getMessage(Locale.ROOT)), 1, Integer::sum);
            }
            return new Inspection(Map.copyOf(observed),count);
        }
    }

    private static final class Source extends SimpleJavaFileObject {
        final String relative, text;
        Source(String relative, String text) throws Exception {
            super(new URI("mem",null,"/"+relative,null), Kind.SOURCE);
            this.relative=relative; this.text=text;
        }
        @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return text; }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}

