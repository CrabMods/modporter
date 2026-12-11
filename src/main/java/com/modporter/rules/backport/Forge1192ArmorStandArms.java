package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Prove direct instance calls to the exact native ArmorStand setter; never generate method bodies. */
public final class Forge1192ArmorStandArms {
    private static final String OWNER = "net.minecraft.world.entity.decoration.ArmorStand";
    private static final String MEMBER = "setShowArms";
    private Forge1192ArmorStandArms() {}

    public static List<Owner> owners(List<Artifact> cp) { return List.of(new Owner(OWNER, cp.get(0).sha256())); }

    public static List<Probe> find(String file, String source) throws Exception {
        need(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java") && !source.contains("\\"),
             "Expected plain Java in the reviewed ArmorStand access scope");
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        var compiler = ToolProvider.getSystemJavaCompiler();
        need(compiler != null, "Full Java compiler required");
        var d = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(d, Locale.ROOT, StandardCharsets.UTF_8)) {
            var input = new SimpleJavaFileObject(URI.create("mem:///" + file), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored) { return source; }
            };
            var task = (JavacTask) compiler.getTask(null, fm, d, List.of("--release","17","-proc:none"), null, List.of(input));
            var unit = task.parse().iterator().next();
            need(d.getDiagnostics().stream().noneMatch(x -> x.getKind() == Diagnostic.Kind.ERROR), "Unparseable ArmorStand access source");
            var pos = Trees.instance(task).getSourcePositions();
            var proofs = new ArrayList<Probe>();
            new TreePathScanner<Void, Void>() {
                @Override public Void visitMemberReference(MemberReferenceTree ref, Void v) {
                    need(!ref.getName().contentEquals(MEMBER), "ArmorStand method references are outside the reviewed instance-call role");
                    return super.visitMemberReference(ref, v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree node, Void v) {
                    if (!(node.getMethodSelect() instanceof MemberSelectTree s) || !s.getIdentifier().contentEquals(MEMBER))
                        return super.visitMethodInvocation(node, v);
                    need(s.getExpression() instanceof IdentifierTree id && !Set.of("super","this").contains(id.getName().toString()) &&
                        node.getArguments().size() == 1 && node.getArguments().get(0) instanceof LiteralTree flag &&
                        flag.getValue() instanceof Boolean && node.getTypeArguments().isEmpty() &&
                        getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree,
                        "Expected an explicit instance setter on a local receiver and a literal Boolean flag");
                    int start = (int) pos.getStartPosition(unit, s), end = (int) pos.getEndPosition(unit, s);
                    need(start >= 0 && end > start, "Missing exact ArmorStand setter span");
                    proofs.add(new Probe(file,hash,start,end,source.substring(start,end),OWNER,MEMBER,true,false,List.of("boolean")));
                    return super.visitMethodInvocation(node, v);
                }
            }.scan(unit,null);
            return List.copyOf(proofs);
        }
    }

    private static void need(boolean good, String reason) {
        if (!good) throw new IllegalArgumentException(reason);
    }
}
