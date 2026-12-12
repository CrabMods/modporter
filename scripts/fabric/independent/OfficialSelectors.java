import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import net.fabricmc.tinyremapper.*;
import net.fabricmc.tinyremapper.api.*;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/**
 * Read-only selector proof for a narrow Mixin subset. Input/error text is
 * untrusted data. Never define, initialize or invoke a project class.
 */
public final class OfficialSelectors {
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/";
    private static final String INJECT = MIXIN + "injection/Inject;";
    private static final String ACCESS = MIXIN + "gen/Accessor;";

    private static void require(boolean ok, String message) throws IOException {
        if (!ok) throw new IOException(message);
    }

    private static Object item(AnnotationNode n, String key) throws IOException {
        Object found = null;
        if (n.values == null) return null;
        for (int i = 0; i < n.values.size(); i += 2) {
            if (key.equals(n.values.get(i))) {
                require(found == null, "repeated Mixin attribute");
                found = n.values.get(i + 1);
            }
        }
        return found;
    }

    private static Object sole(AnnotationNode n, String key) throws IOException {
        Object value = item(n, key);
        require(value instanceof List<?> list && list.size() == 1, "expected a unique Mixin value");
        return ((List<?>) value).getFirst();
    }

    private static List<AnnotationNode> annotations(List<AnnotationNode> a, List<AnnotationNode> b) {
        var result = new ArrayList<AnnotationNode>();
        if (a != null) result.addAll(a);
        if (b != null) result.addAll(b);
        return result;
    }

    private static String target(ClassNode node) throws IOException {
        String owner = null;
        for (var n : annotations(node.visibleAnnotations, node.invisibleAnnotations)) {
            if (!n.desc.equals(MIXIN + "Mixin;")) continue;
            keys(n, "value", "priority");
            require(item(n, "priority") == null || item(n, "priority") instanceof Integer, "invalid priority");
            Object value = sole(n, "value");
            require(owner == null && value instanceof Type t && t.getSort() == Type.OBJECT
                    && item(n, "targets") == null && !Boolean.FALSE.equals(item(n, "remap")),
                    "requires one remapped class target");
            owner = ((Type) value).getInternalName();
        }
        return owner;
    }

    private static ClassNode read(ZipFile z, String name) throws IOException {
        var out = new ClassNode();
        var entry = z.getEntry(name);
        require(entry != null && entry.getSize() > 0 && entry.getSize() <= 8 * 1024 * 1024, "bad class entry");
        try (var stream = z.getInputStream(entry)) {
            new ClassReader(stream).accept(out, ClassReader.SKIP_FRAMES);
        }
        require(name.equals(out.name + ".class"), "mismatched class name");
        return out;
    }

    private static final String SHADOW = MIXIN + "Shadow;";
    private static final String AT = MIXIN + "injection/At;";
    private static final String CALLBACK = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";

    private static void keys(AnnotationNode a, String... allowed) throws IOException {
        var remaining = new HashSet<>(List.of(allowed));
        if (a.values == null) return;
        for (int i = 0; i < a.values.size(); i += 2)
            require(remaining.remove(a.values.get(i)), "unknown or repeated attribute in " + a.desc);
    }

    private static String method(String owner, String name, String desc, TrRemapper remapper) {
        return "L" + remapper.map(owner) + ";" + remapper.mapMethodName(owner, name, desc) + remapper.mapMethodDesc(desc);
    }

    private static void record(Map<String, String> rows, String key, String value) throws IOException {
        String other = rows.put(key, value);
        require(other == null || other.equals(value), "contradictory selector");
    }

    private static final String EXTRA = "Lcom/llamalad7/mixinextras/";
    private static final String RESULT = MIXIN + "injection/callback/CallbackInfoReturnable;";

    private static Set<String> fields(ClassNode node, ClassNode game, TrRemapper mapper) throws IOException {
        var result = new TreeSet<String>();
        for (var f : node.fields) {
            var labels = new TreeSet<String>();
            for (var a : annotations(f.visibleAnnotations, f.invisibleAnnotations)) {
                if (!a.desc.startsWith(MIXIN) && !a.desc.startsWith(EXTRA)) continue;
                require(Set.of(SHADOW, MIXIN+"Final;", MIXIN+"Unique;").contains(a.desc)
                        && labels.add(a.desc), "unsupported or duplicate field annotation");
                keys(a);
            }
            if (labels.isEmpty()) continue;
            String name = f.name;
            if (labels.contains(SHADOW)) {
                require(!labels.contains(MIXIN+"Unique;") && (f.access & 8) == 0, "invalid shadow");
                if (mapper != null) {
                    var targets = game.fields.stream().filter(x -> x.name.equals(f.name)
                            && x.desc.equals(f.desc) && (x.access & 8) == 0).toList();
                    require(targets.size() == 1 && ((targets.getFirst().access & 16) != 0)
                            == labels.contains(MIXIN+"Final;"), "missing or mismatched target field");
                    name = mapper.mapFieldName(game.name, f.name, f.desc);
                    require(!name.equals(f.name), "unmapped shadow");
                    System.out.println("FIELD\t"+node.name+"\t"+f.desc+"\t"+f.name+"\t"+name);
                }
            } else {
                require(labels.equals(Set.of(MIXIN+"Unique;")), "invalid field decoration");
            }
            String desc = mapper == null ? f.desc : mapper.mapDesc(f.desc);
            require(result.add(name + ":" + desc + ":" + labels), "duplicate decorated field");
        }
        return result;
    }

    private record Site(String method, String point, String invocation, String shift, boolean cancel) {}

    private static Map<String, Site> bindings(ClassNode node, TrRemapper mapper) throws IOException {
        var out = new TreeMap<String, Site>();
        for (var m : node.methods) {
            for (var a : annotations(m.visibleAnnotations, m.invisibleAnnotations)) {
                if (!a.desc.startsWith(MIXIN) && !a.desc.startsWith(EXTRA)) continue;
                require((m.access & 8) == 0 && Type.getReturnType(m.desc).getSort() == Type.VOID,
                        "expected instance setter or callback");
                Site spec;
                if (a.desc.equals(ACCESS)) {
                    keys(a);
                    require((m.access & 1024) != 0 && m.name.matches("set[A-Z][a-z][a-zA-Z_0-9]*")
                            && Type.getArgumentCount(m.desc) == 1, "expected inferred setter");
                    spec = new Site(Character.toLowerCase(m.name.charAt(3))+m.name.substring(4),
                            "SET", null, "NONE", false);
                } else {
                    require(a.desc.equals(INJECT) && (m.access & 2) != 0, "unsupported injector");
                    keys(a, "method", "at", "cancellable");
                    Object key = sole(a, "method");
                    require(key instanceof String k && k.matches("(?:<init>|[a-zA-Z_$][a-zA-Z0-9_$]*)"),
                            "unqualified selector required");
                    var at = (AnnotationNode) sole(a, "at");
                    require(at.desc.equals(AT), "not a location");
                    keys(at, "value", "target", "shift");
                    String point = (String) item(at, "value"), call = (String) item(at, "target");
                    String shift = "NONE";
                    if (item(at, "shift") != null) {
                        var parts = (String[]) item(at, "shift");
                        require(parts.length == 2 && parts[0].equals(MIXIN+"injection/At$Shift;")
                                && parts[1].equals("AFTER"), "unsupported shift");
                        shift = parts[1];
                    }
                    require(point.equals("INVOKE") ? call != null && call.matches(
                            "net/minecraft/[A-Za-z0-9_$/.]+\\.[A-Za-z_$][A-Za-z_$0-9]*\\([A-Za-z0-9_$/;\\[]*\\)V")
                            : (point.equals("HEAD") || point.equals("TAIL")) && call == null && shift.equals("NONE"),
                            "unreviewed injection location");
                    require(!key.equals("<init>") || point.equals("TAIL"), "constructor must inject at tail");
                    spec = new Site((String) key, point, call, shift, Boolean.TRUE.equals(item(a, "cancellable")));
                }
                var desc = mapper == null ? m.desc : mapper.mapMethodDesc(m.desc);
                require(out.put(m.name+desc, spec) == null, "ambiguous handler");
            }
        }
        return out;
    }

    private static Map<String, String> selectors(ClassNode node, ClassNode mapped, ClassNode game,
                                                  TrEnvironment env) throws IOException {
        var mapper = env.getRemapper();
        require(bindings(node, mapper).equals(bindings(mapped, null)), "handler or selector changed");
        require(fields(node, game, mapper).equals(fields(mapped, game, null)), "field remap changed");
        var specs = bindings(node, null);
        var rows = new TreeMap<String, String>();
        for (var m : node.methods) {
            var site = specs.get(m.name+m.desc);
            if (site == null) continue;
            if (site.point().equals("SET")) {
                String desc = Type.getArgumentTypes(m.desc)[0].getDescriptor();
                require(game.fields.stream().filter(f -> f.name.equals(site.method()) && f.desc.equals(desc)
                        && (f.access & 24) == 0).count() == 1, "unresolved setter");
                record(rows, site.method(), mapper.mapFieldName(game.name, site.method(), desc)+":"+mapper.mapDesc(desc));
                continue;
            }
            var matches = game.methods.stream().filter(x -> x.name.equals(site.method())
                    && (x.access & (8 | 64 | 1024 | 4096)) == 0).toList();
            require(matches.size() == 1, "unresolved or ambiguous target: " + site.method());
            var target = matches.getFirst();
            String expected = Type.getReturnType(target.desc).getSort() == Type.VOID ? CALLBACK : RESULT;
            String captured = target.desc.substring(0, target.desc.indexOf(')'));
            require(m.desc.equals("("+expected+")V") || m.desc.equals(captured+expected+")V"),
                    "incompatible callback descriptor");
            record(rows, site.method(), method(game.name, target.name, target.desc, mapper));
            if (site.invocation() != null) {
                int count = 0;
                for (var insn : target.instructions) {
                    if (insn instanceof MethodInsnNode call &&
                            (call.owner+"."+call.name+call.desc).equals(site.invocation())) {
                        var owner = env.getClass(call.owner);
                        require(owner != null && owner.getMethod(call.name, call.desc) != null,
                                "unknown invoked member");
                        record(rows, site.invocation(), method(call.owner, call.name, call.desc, mapper));
                        count++;
                    }
                }
                require(count == 1, "expected a unique invoke instruction");
            }
        }
        require(!rows.isEmpty(), "Mixin lacks a proven selector");
        return rows;
    }

    public static void main(String[] args) throws IOException {
        require(args.length == 4, "expected named Tiny v2, named API, named JAR and intermediary JAR");
        var lookup = TinyRemapper.newRemapper().threads(2)
                .withMappings(TinyUtils.createTinyMappingProvider(Path.of(args[0]), "named", "intermediary")).build();
        try (var sdk = new ZipFile(args[1]); var source = new ZipFile(args[2]); var mapped = new ZipFile(args[3])) {
            lookup.readClassPath(Path.of(args[1]));
            var env = lookup.getEnvironment();
            int count = 0;
            for (var entry : Collections.list(source.entries())) {
                if (!entry.getName().endsWith(".class")) continue;
                var node = read(source, entry.getName());
                String owner = target(node);
                var transformed = read(mapped, entry.getName());
                if (owner == null) {
                    require(target(transformed) == null, "unexpected mapped Mixin");
                    continue;
                }
                require(owner.startsWith("net/minecraft/") && env.getRemapper().map(owner).equals(target(transformed)),
                        "class target remapped incorrectly: " + node.name);
                for (var selected : selectors(node, transformed, read(sdk, owner + ".class"), env).entrySet()) {
                    System.out.println(node.name + "\t" + selected.getKey() + "\t" + selected.getValue());
                    count++;
                }
            }
            require(count > 0, "no selectors inspected");
        } finally {
            lookup.finish();
        }
    }
}
