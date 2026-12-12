import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

import com.google.gson.Gson;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;

/**
 * Only expression-level rules with an attributed source symbol and an independently
 * attributed target witness. A draft may have unrelated errors. No author code,
 * project AP, or loader runs here, and no draft is a build or H2 input.
 */
public final class YarnPass {
    private YarnPass() {}

    static final String INJECT = "org.spongepowered.asm.mixin.injection.Inject";
    static final String MIXIN = "org.spongepowered.asm.mixin.Mixin";
    static final String AT = "org.spongepowered.asm.mixin.injection.At";
    static final String CALLBACK = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo";
    static final Map<String,String> TYPES = Map.of(
            YarnContract.DATA, YarnContract.TARGET_DATA, YarnContract.CONTEXT, YarnContract.TYPE);

    static void require(boolean ok, String why) { YarnContract.require(ok, why); }

    record Edit(int start, int end, String text, String rule, String symbol, int anchor) {}
    record Witness(String path, long line, int before, int after, String rule, String symbol) {}
    record Hold(String path, long line, String reason) {}
    record Problem(String path, long line, String code) {}
    record Impact(String path, String owner, String callback, long line, String inputSha256) {}
    record Scope(Set<String> client, String binding, String accepted, Path before, Path after) {}
    record Report(List<Witness> sites, List<Hold> held, List<Problem> targetErrors, List<String> impacts,
                  List<Hold> payloadCandidates,List<Hold> foodCandidates,List<Hold> debugCandidates,
                  List<PositionedPass.Proof> positioners, List<Hold> atlasCandidates) {}
    record Place(String path, int offset, String symbol) {}

    abstract static class Visit extends TreePathScanner<Void,Void> {
        final CompilationUnitTree unit;
        final Trees trees;
        final JavacTask task;
        final String path;
        final String text;

        Visit(JavacTask task, CompilationUnitTree unit, String path) throws IOException {
            this.task = task;
            this.unit = unit;
            trees = Trees.instance(task);
            this.path = path;
            text = unit.getSourceFile().getCharContent(true).toString();
        }

        int start(Tree t) {
            return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit, t));
        }
        int end(Tree t) { return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, t)); }
        String raw(Tree t) { return text.substring(start(t), end(t)); }
        long line(int pos) { return unit.getLineMap().getLineNumber(pos); }
        String name(Element e) { return e instanceof TypeElement t ? t.getQualifiedName().toString() : ""; }
        Element resolved(Tree expr) { return trees.getElement(TreePath.getPath(unit, expr)); }
        String args(ExecutableElement m) {
            return m.getParameters().stream().map(p -> task.getTypes().erasure(p.asType()).toString())
                    .collect(Collectors.joining(",","(",")"));
        }
        String key(ExecutableElement m) {
            return name(m.getEnclosingElement()) + "#" + m.getSimpleName() + args(m);
        }
        String annotation(AnnotationTree a) { return name(resolved(a.getAnnotationType())); }

        String mixin() {
            TreePath p = getCurrentPath();
            while (p != null && !(p.getLeaf() instanceof ClassTree)) p = p.getParentPath();
            if (p == null || !(trees.getElement(p) instanceof TypeElement cls)) return "";
            for (AnnotationMirror annotation : cls.getAnnotationMirrors()) {
                if (!name(annotation.getAnnotationType().asElement()).equals(MIXIN)) continue;
                var entries = annotation.getElementValues().entrySet();
                if (entries.size() != 1) return "";
                var entry = entries.iterator().next();
                if (!entry.getKey().getSimpleName().contentEquals("value")
                        || !(entry.getValue().getValue() instanceof List<?> arr) || arr.size() != 1
                        || !(arr.getFirst() instanceof AnnotationValue v)
                        || !(v.getValue() instanceof DeclaredType ty)) return "";
                return name(ty.asElement());
            }
            return "";
        }

        static String literal(Tree t) {
            return t instanceof LiteralTree l && l.getValue() instanceof String s ? s : null;
        }

        static Map<String,ExpressionTree> values(AnnotationTree tree) {
            Map<String,ExpressionTree> result = new HashMap<>();
            for (var arg : tree.getArguments()) {
                if (arg instanceof AssignmentTree a) result.put(a.getVariable().toString(), a.getExpression());
                else result.put("value", arg);
            }
            return result;
        }

        String at(Map<String,ExpressionTree> map) {
            if (!(map.get("at") instanceof AnnotationTree tree) || !annotation(tree).equals(AT)) return "";
            var vals = values(tree);
            return vals.size() == 1 ? Objects.toString(literal(vals.get("value")), "") : "";
        }

        String selector(ExecutableElement method, AnnotationTree ann) {
            if (!annotation(ann).equals(INJECT)) return "";
            var map = values(ann);
            return mixin() + "#" + literal(map.get("method")) + "@" + at(map) + args(method)
                    + ":" + method.getModifiers().contains(Modifier.STATIC);
        }
    }

    static final class Source extends Visit {
        final List<Edit> edits = new ArrayList<>();
        final Report report;
        final Scope scope;

        Source(JavacTask task, CompilationUnitTree unit, String path, Report report, Scope scope) throws IOException {
            super(task, unit, path);
            this.report = report;
            this.scope = scope;
        }

        void hold(Tree node, String reason) { report.held().add(new Hold(path, line(start(node)), reason)); }
        void edit(int a, int b, String replacement, String rule, String expected, Tree anchor) {
            require(a >= 0 && a <= b && b <= text.length() && !text.substring(a,b).equals(replacement),
                    "invalid edit extent");
            edits.add(new Edit(a,b,replacement,rule,expected,start(anchor)));
        }

        // Short simple names are changed only if javac resolves that exact use to
        // the old type. This intentionally leaves comments and unrelated strings alone.
        boolean type(Tree node) {
            String old = name(trees.getElement(getCurrentPath()));
            String renamed = TYPES.get(old);
            if (renamed == null || start(node) < 0 || end(node) < start(node)) return false;
            String before = raw(node);
            String oldSimple = old.substring(old.lastIndexOf('.') + 1);
            String replacement;
            if (before.equals(old)) replacement = renamed;
            else if (before.equals(oldSimple)) replacement = renamed.substring(renamed.lastIndexOf('.') + 1);
            else {
                hold(node, "tooltip type has annotated or nonliteral spelling");
                return true;
            }
            if (!replacement.equals(before)) edit(start(node), end(node), replacement, "yarn.tooltip-type", renamed, node);
            else note(node, "yarn.tooltip-retained-name", renamed);
            return true;
        }

        void note(Tree ref, String rule, String expected) {
            observations.add(new Edit(start(ref),start(ref),"",rule,expected,start(ref)));
        }
        final List<Edit> observations = new ArrayList<>();

        @Override public Void visitIdentifier(IdentifierTree t, Void v) {
            type(t);
            return super.visitIdentifier(t,v);
        }
        @Override public Void visitMemberSelect(MemberSelectTree t, Void v) {
            if (type(t)) return null;
            if (trees.getElement(getCurrentPath()) instanceof VariableElement toggle
                    && name(toggle.getEnclosingElement()).equals(DebugPass.OPTIONS)
                    && toggle.getSimpleName().contentEquals("debugEnabled"))
                report.debugCandidates().add(new Hold(path,line(start(t)),"raw debug switch"));
            if (trees.getElement(getCurrentPath()) instanceof VariableElement field
                    && name(field.getEnclosingElement()).equals(YarnContract.CONTENT)
                    && field.getSimpleName().contentEquals("EMPTY")) {
                TreePath parent = getCurrentPath().getParentPath();
                TreePath block = parent.getParentPath();
                TreePath caller = block == null ? null : block.getParentPath();
                TypeElement textType = task.getElements().getTypeElement(YarnContract.TEXT);
                if (parent.getLeaf() instanceof ReturnTree r && r.getExpression() == t
                        && block.getLeaf() instanceof BlockTree b && b.getStatements().size() == 1
                        && caller != null && caller.getLeaf() instanceof MethodTree
                        && trees.getElement(caller) instanceof ExecutableElement m
                        && m.getSimpleName().contentEquals("getContent") && m.getParameters().isEmpty()
                        && m.getReturnType().toString().equals(YarnContract.CONTENT)
                        && task.getTypes().isSubtype(m.getEnclosingElement().asType(),textType.asType())
                        && name(resolved(t.getExpression())).equals(YarnContract.CONTENT)
                        && Set.of("TextContent.EMPTY",YarnContract.CONTENT+".EMPTY").contains(raw(t))) {
                    edit(start(t),end(t),YarnContract.PLAIN+".EMPTY","yarn.empty-content",
                            YarnContract.PLAIN+"#EMPTY",t);
                } else hold(t,"TextContent.EMPTY outside an exact Text#getContent return");
            }
            return super.visitMemberSelect(t,v);
        }

        boolean validLiterals(List<? extends ExpressionTree> arguments) {
            if (arguments.isEmpty() || arguments.size() > 2) return false;
            List<String> parts = new ArrayList<>();
            for (ExpressionTree arg : arguments) {
                String s = literal(arg);
                if (s == null || !raw(arg).equals("\"" + s + "\"")) return false;
                parts.add(s);
            }
            if (parts.size() == 1) return parts.getFirst().matches("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+");
            return parts.getFirst().matches("[a-z0-9_.-]+") && parts.getLast().matches("[a-z0-9_./-]+");
        }

        @Override public Void visitNewClass(NewClassTree t, Void v) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement ctor
                    && name(ctor.getEnclosingElement()).equals(PayloadPass.OLD)) {
                report.payloadCandidates().add(new Hold(path,line(start(t)),"legacy play S2C packet"));
            }
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m
                    && name(m.getEnclosingElement()).equals(YarnContract.ID)) {
                if (AtlasPass.sheetArgs(t.getArguments()))
                    report.atlasCandidates().add(new Hold(path,line(start(t)),"legacy HUD atlas"));
                String owner = raw(t.getIdentifier());
                String prefix = text.substring(start(t), end(t.getIdentifier()));
                if (t.getClassBody() == null && t.getEnclosingExpression() == null && t.getTypeArguments().isEmpty()
                        && (owner.equals(YarnContract.ID) || owner.equals("Identifier"))
                        && prefix.matches("new[ \\t\\r\\n]+" + java.util.regex.Pattern.quote(owner))
                        && m.getParameters().stream().allMatch(p -> p.asType().toString().equals("java.lang.String"))
                        && validLiterals(t.getArguments())) {
                    edit(start(t), end(t.getIdentifier()), owner + ".of", "yarn.identifier-valid-literal",
                            YarnContract.ID + "#of" + args(m), t);
                } else {
                    hold(t, "dynamic or decorated Identifier: inspect validation and exception semantics");
                }
            }
            return super.visitNewClass(t,v);
        }

        @Override public Void visitMethodInvocation(MethodInvocationTree t, Void v) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement query
                    && key(query).equals(FoodPass.ITEM+"#getFoodComponent()"))
                report.foodCandidates().add(new Hold(path,line(start(t)),"legacy component"));
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m && key(m).equals(
                    YarnContract.ID + "#of(java.lang.String,java.lang.String)")) {
                // The old nullable factory retained its intermediary id but changed its name.
                if (t.getMethodSelect() instanceof MemberSelectTree s
                        && name(resolved(s.getExpression())).equals(YarnContract.ID)
                        && raw(s).endsWith(".of") && validLiterals(t.getArguments())) {
                    edit(end(s)-2,end(s),"tryParse","yarn.identifier-nullable",
                            YarnContract.ID+"#tryParse"+args(m), t);
                } else {
                    hold(t, "old nullable Identifier.of differs from new throwing factory");
                }
            }
            return super.visitMethodInvocation(t,v);
        }

        @Override public Void visitMemberReference(MemberReferenceTree t, Void v) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m
                    && name(m.getEnclosingElement()).equals(YarnContract.ID)
                    && (m.getSimpleName().contentEquals("of") || m.getKind() == ElementKind.CONSTRUCTOR)) {
                hold(t, "Identifier method reference needs a separately attributed functional type");
            }
            return super.visitMemberReference(t,v);
        }

        @Override public Void visitMethod(MethodTree t, Void v) {
            if (!(trees.getElement(getCurrentPath()) instanceof ExecutableElement m)) return super.visitMethod(t,v);
            for (var a : t.getModifiers().getAnnotations()) {
                if (!annotation(a).equals(INJECT)) continue;
                String owner = mixin();
                var map = values(a);
                String method = literal(map.get("method"));
                boolean exact = t.getModifiers().getAnnotations().size() == 1
                        && t.getBody() != null && t.getTypeParameters().isEmpty()
                        && t.getReceiverParameter() == null && t.getThrows().isEmpty()
                        && m.getReturnType().getKind() == TypeKind.VOID
                        && method != null && raw(map.get("method")).equals("\""+method+"\"")
                        && m.getModifiers().contains(Modifier.PRIVATE);
                PositionedPass.apply(this,t,m,a,owner,method,exact);
                if (owner.equals(YarnContract.COMPONENT) && YarnContract.CONVERT.equals(method)) {
                    String rest = "," + CALLBACK + "Returnable)";
                    if (exact && at(map).equals("HEAD")
                            && map.keySet().equals(Set.of("method","at","cancellable"))
                            && map.get("cancellable") instanceof LiteralTree l && Boolean.TRUE.equals(l.getValue())
                            && m.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC))
                            && args(m).equals("(" + YarnContract.DATA + rest)
                            && m.getParameters().getLast().asType().toString().equals(
                                    CALLBACK + "Returnable<" + YarnContract.COMPONENT + ">")) {
                        var old = map.get("method");
                        edit(start(old), end(old), "\"" + YarnContract.NEXT_CONVERT + "\"",
                                "yarn.tooltip-selector", owner + "#" + YarnContract.NEXT_CONVERT
                                        + "@HEAD(" + YarnContract.TARGET_DATA + rest + ":true", t);
                    } else hold(t, "unsupported tooltip factory injection shape");
                }
                if (owner.equals(YarnContract.MANAGER) && "onPlayerConnect".equals(method)) {
                    String leading = "(net.minecraft.network.ClientConnection,net.minecraft.server.network.ServerPlayerEntity,";
                    String param = "modPorterClientData";
                    if (exact && at(map).equals("TAIL") && map.keySet().equals(Set.of("method","at"))
                            && m.getModifiers().equals(Set.of(Modifier.PRIVATE))
                            && args(m).equals(leading + CALLBACK + ")") && !text.contains(param)) {
                        int pos = start(t.getParameters().getLast());
                        edit(pos, pos, YarnContract.CLIENT + " " + param + ", ", "yarn.connection-data",
                                owner + "#onPlayerConnect@TAIL" + leading + YarnContract.CLIENT + "," + CALLBACK
                                        + "):false", t);
                    } else hold(t, "unsupported connection injection shape");
                }
                if (owner.equals(YarnContract.STACK) && method != null && method.startsWith("getTooltip")) {
                    String oldParams = "(net.minecraft.entity.player.PlayerEntity," + YarnContract.CONTEXT
                            + "," + CALLBACK + "Returnable)";
                    String ignored = "modPorterTooltipContext";
                    String className = name(m.getEnclosingElement());
                    if (exact && scope.client().contains(className) && YarnContract.TOOLTIP.equals(method)
                            && at(map).equals("RETURN") && map.keySet().equals(Set.of("method","at"))
                            && m.getModifiers().equals(Set.of(Modifier.PRIVATE)) && args(m).equals(oldParams)
                            && m.getParameters().getLast().asType().toString().equals(
                                    CALLBACK + "Returnable<java.util.List>")
                            && !text.contains(ignored)) {
                        var row = new Impact(path, className, m.getSimpleName().toString(), line(start(t)),
                                YarnContract.sha(text.getBytes(StandardCharsets.UTF_8)));
                        String impactJson = intent(row,scope.binding());
                        report.impacts().add(impactJson);
                        if (scope.accepted() == null) {
                            hold(t, "getTooltip: review hidden branch mutation and event scope");
                            continue;
                        }
                        require(impactJson.equals(scope.accepted()) && report.impacts().size() == 1,
                                "stale or ambiguous tooltip impact");
                        var original = map.get("method");
                        var point = values((AnnotationTree)map.get("at")).get("value");
                        require(raw(point).equals("\"RETURN\""), "unexpected @At literal");
                        String symbol = owner + "#" + YarnContract.NEXT_TOOLTIP +
                                "@TAIL(net.minecraft.item.Item.TooltipContext,net.minecraft.entity.player.PlayerEntity,"
                                + YarnContract.TYPE + "," + CALLBACK + "Returnable):false";
                        edit(start(point),end(point),"\"TAIL\"",YarnContract.SCOPE,symbol,t);
                        edit(start(original),end(original),"\"" + YarnContract.NEXT_TOOLTIP + "\"",
                                "yarn.tooltip-method",symbol,t);
                        int first = start(t.getParameters().getFirst());
                        edit(first,first,"net.minecraft.item.Item.TooltipContext " + ignored + ", ",
                                "yarn.tooltip-context",symbol,t);
                    } else hold(t,"unsupported tooltip callback, config or selector");
                }
            }
            return super.visitMethod(t,v);
        }

        String apply() {
            List<Edit> all = new ArrayList<>(edits);
            all.addAll(observations);
            all.sort(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end));
            var result = new StringBuilder();
            int cursor = 0;
            for (Edit e : all) {
                require(cursor <= e.start(), "overlapping source rules");
                result.append(text,cursor,e.start()).append(e.text());
                cursor = e.end();
                int pos = e.anchor();
                for (Edit prior : edits) {
                    if (prior.end() <= e.anchor()) pos += prior.text().length() - (prior.end()-prior.start());
                    else require(prior.start() >= e.anchor(), "overlapping witness");
                }
                boolean sibling=e.rule().equals(PositionedPass.RULE+".explicit");
                if (sibling) {
                    int annotation=e.text().indexOf('@');
                    require(annotation>=0,"generated callback lacks an annotation");
                    pos=result.length()-e.text().length()+annotation;
                }
                report.sites().add(new Witness(path, line(sibling?e.anchor():e.start()), e.anchor(), pos,
                        e.rule(), e.symbol()));
            }
            return result.append(text,cursor,text.length()).toString();
        }
    }

    static final class Target extends Visit {
        final Set<Place> symbols;
        final Set<Place> positions;
        Target(JavacTask task, CompilationUnitTree unit, String path, Set<Place> symbols, Set<Place> positions) throws IOException {
            super(task, unit, path);
            this.symbols = symbols;
            this.positions = positions;
        }
        void add(Tree t, String value) {
            if (!value.isEmpty()) symbols.add(new Place(path,start(t),value));
        }
        @Override public Void visitIdentifier(IdentifierTree t, Void v) {
            add(t,name(trees.getElement(getCurrentPath())));
            return super.visitIdentifier(t,v);
        }
        @Override public Void visitMemberSelect(MemberSelectTree t, Void v) {
            add(t,name(trees.getElement(getCurrentPath())));
            if (trees.getElement(getCurrentPath()) instanceof VariableElement field
                    && name(field.getEnclosingElement()).equals(YarnContract.PLAIN)
                    && name(resolved(t.getExpression())).equals(YarnContract.PLAIN)
                    && field.getSimpleName().contentEquals("EMPTY"))
                add(t,YarnContract.PLAIN+"#EMPTY");
            return super.visitMemberSelect(t,v);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t, Void v) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m
                    && m.getModifiers().contains(Modifier.STATIC)
                    && m.getReturnType().toString().equals(YarnContract.ID)
                    && t.getMethodSelect() instanceof MemberSelectTree sel
                    && name(resolved(sel.getExpression())).equals(YarnContract.ID)) add(t,key(m));
            return super.visitMethodInvocation(t,v);
        }
        @Override public Void visitMethod(MethodTree t, Void v) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                for (var a : t.getModifiers().getAnnotations()) {
                    String symbol=selector(m,a);
                    if (positions.contains(new Place(path,start(t),symbol))) {
                        PositionedPass.verifyHandler(this,t,m,a,true,args(m).equals(PositionedPass.EXTRA));
                        var target=task.getElements().getTypeElement(mixin());
                        require(target!=null && trees.getPath(target)==null,"source shadows external renderer");
                    }
                    add(t,symbol);
                }
            }
            return super.visitMethod(t,v);
        }
    }

    static String name(Path dir, JavaFileObject file) {
        return dir.relativize(Path.of(file.toUri())).toString().replace('\\','/');
    }

    static void attribute(Path base, List<String> paths, String cp, Path draft, Report report, Scope scope) throws IOException {
        boolean source = draft != null;
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diag = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(diag,Locale.ROOT,StandardCharsets.UTF_8)) {
            var files = paths.stream().map(base::resolve).toList();
            var task = (JavacTask)compiler.getTask(null,fm,diag,List.of(
                    "--release",source ? "17" : "21","-proc:none","-implicit:none","-Xmaxerrs","512",
                    "-sourcepath","empty","-processorpath","empty","-classpath",cp),
                    null,fm.getJavaFileObjectsFromPaths(files));
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();
            var errors = diag.getDiagnostics().stream()
                    .filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
            require(errors.size() < 512, "diagnostic limit exceeded");
            for (var d : errors) {
                String path = d.getSource() == null ? "" : name(base,d.getSource());
                require(!source, "unattributed source: " + path + ":" + d.getLineNumber() + ": " + d.getCode());
                require(paths.contains(path), "invalid target classpath or source");
                report.targetErrors().add(new Problem(path,d.getLineNumber(),d.getCode()));
            }
            require(units.size() == paths.size(), "incomplete source analysis");
            Set<Place> symbols = new HashSet<>();
            Set<Place> positions=new HashSet<>();
            if (!source) {
                for (var site:report.sites()) if (site.rule().startsWith(PositionedPass.RULE+".")) {
                    positions.add(new Place(site.path(),site.after(),site.symbol()));
                    require(report.targetErrors().stream().noneMatch(error->site.path().equals(error.path())),
                            "error in positioned callback");
                }
            }
            for (var unit : units) {
                String path = name(base,unit.getSourceFile());
                require(paths.contains(path), "unexpected source file");
                String pkg = String.valueOf(unit.getPackageName());
                require(!pkg.matches("(?:java|javax|jdk|net\\.minecraft|net\\.fabricmc|org\\.spongepowered)(?:\\..*)?"),
                        "source shadows platform symbol");
                if (source) {
                    var pass = new Source(task,unit,path,report,scope);
                    require(!pass.text.matches("(?s).*\\\\u+[a-fA-F0-9]{4}.*"), "unsupported unicode escape");
                    pass.scan(unit,null);
                    Path file = draft.resolve(path);
                    Files.createDirectories(file.getParent());
                    Files.writeString(file,pass.apply(),StandardOpenOption.CREATE_NEW);
                } else {
                    new Target(task,unit,path,symbols,positions).scan(unit,null);
                }
            }
            if (!source) {
                for (Witness w : report.sites()) {
                    require(symbols.contains(new Place(w.path(),w.after(),w.symbol())),
                            "target binding failed: " + w.path() + ":" + w.line() + " " + w.symbol());
                }
            }
        }
    }


    static String intent(Impact impact, String binding) {
        Map<String,Object> payload = new LinkedHashMap<>();
        payload.put("schema",1);
        payload.put("rule",YarnContract.SCOPE);
        payload.put("basis_sha256",binding);
        payload.put("site",impact);
        payload.put("from","net.minecraft.item.ItemStack#" + YarnContract.TOOLTIP + "@RETURN");
        payload.put("to","net.minecraft.item.ItemStack#" + YarnContract.NEXT_TOOLTIP + "@TAIL");
        payload.put("skip_only",YarnContract.HIDDEN_GUARD);
        payload.put("delta","On the native immutable early return: no handler, mutation, or downstream events.");
        payload.put("preserve",List.of("Same mutable list and original callback body, order and event calls",
                "Creative tooltip type still reaches the mutable tail, including HIDE_TOOLTIP",
                "No change to HUD visibility or other hook policy"));
        payload.put("alternative","Hold this hook. Never infer visibility from an empty list or copy the result.");
        return new Gson().toJson(payload) + "\n";
    }

    public static void main(String[] args) throws IOException {
        require(args.length == 9 || args.length == 11, "source, list, old/new API, old/new classpaths draft, client mixins and intent required");
        Path base = Path.of(args[0]).toRealPath();
        Path draft = Path.of(args[6]).toAbsolutePath().normalize();
        require(!Files.exists(draft,LinkOption.NOFOLLOW_LINKS) && !draft.startsWith(base)
                && !base.startsWith(draft), "needs fresh independent draft");
        var files = Files.readAllLines(Path.of(args[1]));
        require(!files.isEmpty() && files.size() <= 4096 && new HashSet<>(files).size() == files.size(),
                "invalid source list");
        for (String name : files) {
            Path f = base.resolve(name);
            require(name.matches("[a-zA-Z0-9_$-]+(?:/[a-zA-Z0-9_$-]+)*/[a-zA-Z_$][a-zA-Z0-9_$]*\\.java")
                    && f.equals(f.toRealPath()) && f.startsWith(base) && Files.size(f) <= 2_000_000,
                    "invalid Java path");
        }
        YarnContract.verify(Path.of(args[2]),false);
        YarnContract.verify(Path.of(args[3]),true);
        Report report = new Report(new ArrayList<>(),new ArrayList<>(),new ArrayList<>(),
                new ArrayList<>(),new ArrayList<>(),new ArrayList<>(),new ArrayList<>(),new ArrayList<>(),
                new ArrayList<>());
        require(args[8].matches("[0-9a-f]{64}"), "need an independently pinned input set");
        String accepted = null;
        if (args.length == 11) {
            byte[] raw = Files.readAllBytes(Path.of(args[9]));
            require(raw.length > 0 && raw.length <= 32768 && YarnContract.sha(raw).equals(args[10]),
                    "intent digest mismatch");
            accepted = new String(raw, StandardCharsets.UTF_8);
            require(Arrays.equals(accepted.getBytes(StandardCharsets.UTF_8),raw),"invalid UTF-8");
        }
        var scope = new Scope(Set.copyOf(Files.readAllLines(Path.of(args[7]))),args[8],accepted,
                Path.of(args[2]),Path.of(args[3]));
        Files.createDirectory(draft);
        attribute(base,files,args[4],draft,report,scope);
        require(accepted == null || report.impacts().size() == 1, "no unique approved hook");
        attribute(draft,files,args[5],null,report,scope);
        System.out.println(new Gson().toJson(report));
    }
}
