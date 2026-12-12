package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import static com.modporter.rules.forge1182to1192.TypedCommittedBlockRoundTrip.*;

/**
 * Adjacent committed registry reads. The target holder table is identity-indexed: unlike the
 * inverse key API, querying it does not dispatch to a mod's Block.hashCode or Block.equals.
 * Admission is separate from the historical exact-class/guarded inverse-key contract.
 */
final class TypedBlockHolderLookup {
    private static final String REGISTRIES = "net.minecraftforge.registries.ForgeRegistries";
    private static final String REGISTRY = "net.minecraftforge.registries.IForgeRegistry";
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String ENTRY = "net.minecraftforge.registries.ForgeRegistryEntry";
    private static final String LOCATION = "net.minecraft.resources.ResourceLocation";
    private static final String HOLDER = "net.minecraft.core.Holder";
    private static final String KEY = "net.minecraft.resources.ResourceKey";
    private static final String OPTIONAL = "java.util.Optional";

    record Read(String file, int start, int end, int line, String receiver, String method, int first, int last,
                TypedPrivateBlockFlow.Proof flow, boolean stateRead) {
        String replacement() {
            String value = stateRead ? "java.util.Objects.requireNonNull(" + receiver + ")" : receiver;
            return REGISTRIES + ".BLOCKS.getHolder(" + value + ").filter(" + HOLDER + "::isBound)" +
                ".flatMap(" + HOLDER + "::unwrapKey).map(" + KEY + "::location).orElse(null)";
        }
        boolean protects(String path, long position) {
            return file.equals(path) && (first <= position && position < last ||
                flow != null && flow.protectedMethods().stream().anyMatch(range -> range.contains(position)));
        }
    }
    record Hold(String file, int line, String reason) {}
    record Plan(Map<String,String> sources, List<Read> reads, List<Hold> holds) {
        Map<String,String> staged() {
            var after = new TreeMap<>(sources);
            for (int i = reads.size() - 1; i >= 0; --i) {
                var read = reads.get(i);
                var text = after.get(read.file);
                check(text.substring(read.start,read.end).equals(read.receiver + ".getRegistryName()"),
                    "Original getter drift or overlapping block edits");
                after.put(read.file, text.substring(0, read.start) + read.replacement() + text.substring(read.end));
            }
            return Map.copyOf(after);
        }
        void verify(List<HistoricJavaAttribution.Unit> units) {
            var staged = staged();
            check(units.size() == sources.size(), "Incomplete block member verification");
            int total = 0;
            for (var u : units) {
                check(u.source().equals(staged.get(u.relativePath())), "Unexpected block postimage");
                var positions = new HashMap<Integer, Read>();
                int offset = 0;
                for (var r : reads) if (r.file.equals(u.relativePath())) {
                    check(positions.put(r.start + offset, r) == null, "Overlapping target block sites");
                    offset += r.replacement().length() - (r.end - r.start);
                }
                total += positions.size();
                if (positions.isEmpty()) continue;
                new TreePathScanner<Void,Void>() {
                    @Override public Void visitMethodInvocation(MethodInvocationTree c, Void unused) {
                        int start = position(u,c,false);
                        var r = positions.get(start);
                        if (r != null && position(u,c,true) == start + r.replacement().length()) {
                            verifyProjection(u, getCurrentPath(), c, r);
                            positions.remove(start);
                        }
                        return super.visitMethodInvocation(c,unused);
                    }
                }.scan(u.tree(),null);
                check(positions.isEmpty(), "Missing bound target block expression");
            }
            check(total == reads.size(), "Lost block member in staged graph");
        }
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units) {
        return inspect(units,false);
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units, boolean privateArguments) {
        return inspect(units,privateArguments,false);
    }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units, boolean privateArguments, boolean states) {
        var sources = new TreeMap<String,String>();
        var reads = new ArrayList<Read>();
        var holds = new ArrayList<Hold>();
        for (var u : units) {
            check(sources.put(u.relativePath(), u.source()) == null, "Repeated source in block graph");
            String pkg = u.tree().getPackageName() + ".";
            for (var prefix : List.of("java.", "javax.", "net.minecraft.", "net.minecraftforge.", "com.mojang."))
                check(!pkg.startsWith(prefix), "Authored declaration occupies a stock namespace");
            new TreePathScanner<Void,Void>() {
                @Override public Void visitMethodInvocation(MethodInvocationTree c, Void unused) {
                    if (c.getMethodSelect() instanceof MemberSelectTree call &&
                            member(u,c,ENTRY,"getRegistryName",0) && exact(u,type(u,call.getExpression()),BLOCK)) {
                        int start = position(u,c,false), end = position(u,c,true);
                        int line = Math.toIntExact(u.tree().getLineMap().getLineNumber(start));
                        var receiver = call.getExpression();
                        int until = position(u,receiver,true);
                        check(start >= 0 && until > start && end > until && end <= u.source().length(),
                            "Unproved block getter coordinates");
                        String reason = holderReason(u,getCurrentPath(),receiver);
                        TypedPrivateBlockFlow.Proof flow = null;
                        if (privateArguments && reason != null) {
                            flow = TypedPrivateBlockFlow.inspect(u,getCurrentPath(),receiver);
                            if (flow != null) reason = null;
                        }
                        boolean stateRead = false;
                        if (states && reason != null) {
                            flow = TypedFrozenBlockState.inspect(u,getCurrentPath(),receiver);
                            if (flow != null) {
                                reason = null;
                                stateRead = true;
                            } else {
                                reason = "No guarded native block path: unregistered blocks may have explicit names";
                            }
                        }
                        var method = scope(getCurrentPath());
                        if (!u.source().substring(until,end).equals(".getRegistryName()"))
                            reason = "Getter contains type arguments, comments or noncanonical tokens";
                        if (method == null) reason = "Not a method-local committed read";
                        if (reason != null) holds.add(new Hold(u.relativePath(),line,reason));
                        else {
                            var host = (MethodTree)method.getLeaf();
                            reads.add(new Read(u.relativePath(),start,end,line,u.source().substring(start,until),
                                context(u, getCurrentPath(), method), position(u,host,false),position(u,host,true),flow,stateRead));
                        }
                    }
                    return super.visitMethodInvocation(c,unused);
                }
            }.scan(u.tree(),null);
        }
        reads.sort(Comparator.comparing(Read::file).thenComparingInt(Read::start));
        holds.sort(Comparator.comparing(Hold::file).thenComparingInt(Hold::line));
        // A sibling unproved read in the same method must not be hidden by a supported one.
        return new Plan(Map.copyOf(sources),List.copyOf(reads),List.copyOf(holds));
    }

    private static TreePath scope(TreePath p) {
        for (; p != null; p = p.getParentPath()) {
            var t = p.getLeaf();
            if (t instanceof MethodTree) return p;
            if (t instanceof ClassTree || t instanceof LambdaExpressionTree) return null;
        }
        return null;
    }
    private static String context(HistoricJavaAttribution.Unit u, TreePath read, TreePath method) {
        check(method != null, "Target block lookup left its method");
        var chain = new StringBuilder();
        for (var p = read.getParentPath();; p = p.getParentPath()) {
            var current = p.getLeaf();
            if (current instanceof MethodInvocationTree || p == method) {
                var e = u.trees().getElement(p);
                check(e instanceof ExecutableElement && e.getEnclosingElement() instanceof TypeElement,
                    "Unbound enclosing block member");
                var owner = (TypeElement)e.getEnclosingElement();
                check(!owner.getQualifiedName().toString().isEmpty(), "Anonymous consuming block owner");
                chain.append(owner.getQualifiedName()).append('#').append(e.getSimpleName()).append(':')
                    .append(e.asType()).append(';');
            }
            if (p == method) return chain.toString();
        }
    }
    private static void verifyProjection(HistoricJavaAttribution.Unit u, TreePath path, MethodInvocationTree c, Read r) {
        check(member(u,c,OPTIONAL,"orElse",1) && c.getArguments().get(0).getKind()==Tree.Kind.NULL_LITERAL &&
            exact(u,type(u,c),LOCATION), "Target block lookup has a different nullable result");
        var map = receiver(c);
        reference(u,map,"map",KEY,"location");
        var unwrap = receiver(map);
        reference(u,unwrap,"flatMap",HOLDER,"unwrapKey");
        var bound = receiver(unwrap);
        reference(u,bound,"filter",HOLDER,"isBound");
        var lookup = receiver(bound);
        check(member(u,lookup,REGISTRY,"getHolder",1) && lookup.getMethodSelect() instanceof MemberSelectTree select &&
            nativeRegistry(u,select.getExpression()), "Not the native block holder registry");
        var block = lookup.getArguments().get(0);
        if (r.stateRead) {
            check(block instanceof MethodInvocationTree verified && TypedFrozenBlockState.stockNullGuard(u,verified) &&
                exact(u,type(u,verified),BLOCK), "Lost native state receiver check");
            block = ((MethodInvocationTree)block).getArguments().get(0);
            var after = TypedFrozenBlockState.inspect(u,path,block);
            check(after != null && r.flow.edges().equals(after.edges()), "Changed state flow or binding");
        } else if (r.flow == null) {
            check(holderReason(u,path,block)==null, "Unproven target block local");
        } else {
            var after = TypedPrivateBlockFlow.inspect(u,path,block);
            check(after != null && r.flow.edges().equals(after.edges()),
                "Changed block argument graph or target method signatures");
        }
        check(exact(u,type(u,block),BLOCK) &&
            u.source().substring(position(u,block,false),position(u,block,true)).equals(r.receiver) &&
            context(u,path,scope(path)).equals(r.method), "Changed block origin, null guard or consuming overload");
    }
    private static MethodInvocationTree receiver(MethodInvocationTree c) {
        return (MethodInvocationTree)((MemberSelectTree)c.getMethodSelect()).getExpression();
    }
    private static void reference(HistoricJavaAttribution.Unit u, MethodInvocationTree c, String op, String owner, String name) {
        check(member(u,c,OPTIONAL,op,1) && c.getArguments().get(0) instanceof MemberReferenceTree ref &&
                binding(u,ref) instanceof ExecutableElement e && owner(u,e,owner) &&
                e.getSimpleName().contentEquals(name) && e.getParameters().isEmpty() &&
                binding(u,ref.getQualifierExpression()) instanceof TypeElement t && exact(u,t.asType(),owner),
            "Block holder method reference does not resolve to stock " + owner + "." + name);
    }
    private static void check(boolean ok,String why) {
        if (!ok) throw new IllegalArgumentException(why);
    }
}
