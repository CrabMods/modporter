package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** One native direct registration role, immutable on both sides of the paired access proof. */
public final class Forge1192BooleanGameruleCallback {
    private static final String RULES = "net.minecraft.world.level.GameRules";
    private static final String BOOLEAN = RULES + "$BooleanValue";
    private Forge1192BooleanGameruleCallback() {}

    public static List<Owner> owners(List<Artifact> cp) {
        return List.of(new Owner(RULES, cp.get(0).sha256()), new Owner(BOOLEAN, cp.get(0).sha256()));
    }

    public static List<Probe> find(String file, String text) throws Exception {
        demand(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java") && !text.contains("\\"),
            "Expected explicit unescaped native gamerule call");
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        var compiler = ToolProvider.getSystemJavaCompiler();
        demand(compiler != null, "Full Java compiler required for gamerule access proof");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var input = new SimpleJavaFileObject(URI.create("mem:///" + file), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignored) { return text; }
        };
        try (var fm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            JavacTask javac = (JavacTask) compiler.getTask(null, fm, diagnostics, List.of("--release", "17", "-proc:none"), null, List.of(input));
            var unit = javac.parse().iterator().next();
            demand(diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR), "Unparseable gamerule source graph");
            var pos = Trees.instance(javac).getSourcePositions();
            var matches = new ArrayList<Probe>();
            new TreePathScanner<Void, Void>() {
                void add(MemberSelectTree t, String owner, List<String> parameters) {
                    int start = (int) pos.getStartPosition(unit, t), end = (int) pos.getEndPosition(unit, t);
                    demand(start >= 0 && end > start, "Unbound gamerule expression span");
                    matches.add(Probe.qualifiedStatic(file, hash, start, text.substring(start,end), owner, t.getIdentifier().toString(), parameters));
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
                    if (!(call.getMethodSelect() instanceof MemberSelectTree f) || !f.getIdentifier().contentEquals("create") ||
                        !Set.of("BooleanValue","GameRules.BooleanValue",BOOLEAN.replace('$','.')).contains(f.getExpression().toString()))
                        return super.visitMethodInvocation(call, unused);
                    var args = call.getArguments();
                    demand(args.size() == 2 && args.get(0) instanceof LiteralTree l && l.getValue() instanceof Boolean &&
                        args.get(1) instanceof LambdaExpressionTree callback && callback.getParameters().size() == 2 &&
                        call.getTypeArguments().isEmpty(), "Requires the boolean default and an explicit two-argument change callback");
                    var parent = getCurrentPath().getParentPath();
                    demand(parent != null && parent.getLeaf() instanceof MethodInvocationTree,
                         "Gamerule type must be consumed directly by native GameRules.register");
                    var outer = (MethodInvocationTree) parent.getLeaf();
                    demand(outer.getMethodSelect() instanceof MemberSelectTree r && r.getIdentifier().contentEquals("register") &&
                        Set.of("GameRules", RULES).contains(r.getExpression().toString()) && outer.getArguments().size() == 3 &&
                        outer.getArguments().get(0) instanceof LiteralTree k && k.getValue() instanceof String name &&
                        name.matches("[A-Za-z0-9_.-]{1,128}") && outer.getArguments().get(2) == call && outer.getTypeArguments().isEmpty(),
                        "Gamerule type must be consumed directly by native GameRules.register and a literal rule name");
                    add(f, BOOLEAN, List.of("boolean", "java.util.function.BiConsumer"));
                    add((MemberSelectTree) outer.getMethodSelect(), RULES, List.of("java.lang.String", RULES + ".Category", RULES + ".Type"));
                    return super.visitMethodInvocation(call, unused);
                }
            }.scan(unit, null);
            demand(matches.size() <= 16, "Gamerule access callback scope exceeds the bounded source role");
            return List.copyOf(matches);
        }
    }

    private static void demand(boolean okay, String detail) { if (!okay) throw new IllegalArgumentException(detail); }
}
