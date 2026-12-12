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
public final class YarnUiSelectors {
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
            keys(n, "value");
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

    private static final String MODIFY = MIXIN + "injection/ModifyArg;";
    private static final String EXPRESSION = "Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;";
    private static final String SHADOW = MIXIN + "Shadow;";
    private static final String AT = MIXIN + "injection/At;";
    private static final String CALLBACK = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";

    private static void keys(AnnotationNode a, String... allowed) throws IOException {
        var remaining = new HashSet<>(List.of(allowed));
        if (a.values == null) return;
        for (int i = 0; i < a.values.size(); i += 2)
            require(remaining.remove(a.values.get(i)), "unknown or repeated attribute in " + a.desc);
    }

    private static String selector(AnnotationNode n, MethodNode handler) throws IOException {
        if (n.desc.equals(ACCESS)) {
            keys(n, "value");
            Object key = item(n, "value");
            if (key == null) {
                require(handler.name.matches("get[A-Z][a-z][A-Za-z0-9_]*"), "cannot infer accessor name");
                return Character.toLowerCase(handler.name.charAt(3)) + handler.name.substring(4);
            }
            require(key instanceof String s && s.matches("[a-zA-Z_][a-zA-Z_0-9]*"), "invalid accessor name");
            return (String) key;
        }
        Object key = sole(n, "method");
        require(key instanceof String s && !s.isBlank(), "expected one method selector");
        return (String) key;
    }

    private record Site(String annotation, String key, String at, int ordinal, int argument) {}

    private static Site site(AnnotationNode n, MethodNode handler) throws IOException {
        if (n.desc.equals(ACCESS)) return new Site(ACCESS, selector(n, handler), "", -1, -1);
        Object at;
        int arg = -1;
        switch (n.desc) {
            case INJECT -> {
                keys(n, "method", "at", "locals");
                Object capture = item(n, "locals");
                require(capture instanceof String[] a && a.length == 2
                        && a[0].equals(MIXIN + "injection/callback/LocalCapture;")
                        && a[1].equals("CAPTURE_FAILEXCEPTION"), "unexpected local capture semantics");
                require(handler.desc.startsWith("(" + CALLBACK) && handler.desc.endsWith(")V"),
                        "unsupported callback descriptor");
                at = sole(n, "at");
            }
            case MODIFY -> {
                keys(n, "method", "at", "index");
                if (item(n, "index") != null) {
                    require(item(n, "index") instanceof Integer i && i >= 0, "bad modified argument");
                    arg = (Integer) item(n, "index");
                }
                at = item(n, "at");
            }
            case EXPRESSION -> {
                keys(n, "method", "at", "require", "expect", "allow");
                for (String key : List.of("require", "expect", "allow"))
                    require(Integer.valueOf(1).equals(item(n, key)), "unexpected expression cardinality");
                at = sole(n, "at");
            }
            default -> throw new IOException("unreviewed annotation: " + n.desc);
        }
        require(at instanceof AnnotationNode a && AT.equals(a.desc), "missing invocation annotation");
        var point = (AnnotationNode) at;
        keys(point, "value", "target", "ordinal");
        Object raw = item(point, "target");
        require("INVOKE".equals(item(point, "value")) && raw instanceof String s && !s.isEmpty(),
                "only literal invocation targets are covered");
        Object ordinal = item(point, "ordinal");
        require(ordinal == null || Integer.valueOf(0).equals(ordinal), "non-first ordinal");
        return new Site(n.desc, selector(n, handler), (String) raw, ordinal == null ? -1 : 0, arg);
    }

    private static Map<String, Site> bindings(ClassNode node, TrRemapper mapper) throws IOException {
        var result = new TreeMap<String, Site>();
        for (var handler : node.methods) {
            for (var a : annotations(handler.visibleAnnotations, handler.invisibleAnnotations)) {
                if (!a.desc.startsWith(MIXIN) && !a.desc.startsWith("Lcom/llamalad7/mixinextras/")) continue;
                String desc = mapper == null ? handler.desc : mapper.mapMethodDesc(handler.desc);
                require(result.put(handler.name + desc, site(a, handler)) == null, "two handler annotations");
            }
        }
        require(!result.isEmpty(), "empty Mixin target");
        return result;
    }

    private static MethodNode targetMethod(ClassNode type, String key) throws IOException {
        var methods = type.methods.stream().filter(m -> m.name.equals(key) || (m.name+m.desc).equals(key)).toList();
        require(methods.size() == 1, "missing or ambiguous injector method " + key);
        return methods.getFirst();
    }
    private static String method(String owner, String name, String desc, TrRemapper remapper) {
        return "L" + remapper.map(owner) + ";" + remapper.mapMethodName(owner, name, desc) + remapper.mapMethodDesc(desc);
    }

    private static MethodInsnNode invocation(Site spec, MethodNode target, MethodNode handler,
                                             TrEnvironment env) throws IOException {
        var calls = new ArrayList<MethodInsnNode>();
        for (var node : target.instructions) {
            if (node instanceof MethodInsnNode m && spec.at().equals("L"+m.owner+";"+m.name+m.desc))
                calls.add(m);
        }
        require(calls.size() == 1, "missing or ambiguous actual invocation " + spec.at());
        var call = calls.getFirst();
        require(env.getClass(call.owner) != null && env.getClass(call.owner).resolveMethod(call.name, call.desc) != null,
                "unresolved invocation owner");
        require((target.access & 8) == (handler.access & 8), "mismatched static injector");
        if (spec.annotation().equals(INJECT)) {
            String grid = "Lnet/minecraft/client/gui/widget/GridWidget;";
            require((target.access & 8) == 0 && target.desc.equals("()V")
                    && handler.desc.equals("(" + CALLBACK + grid + ")V"), "unexpected local prefix");
            // The on-disk LVT is a necessary check here, not proof of the
            // live Mixin frame. Retain a separate real weaving gate.
            int offset = target.instructions.indexOf(call);
            var first = target.localVariables.stream().filter(v -> v.index == 1
                    && target.instructions.indexOf(v.start) <= offset
                    && offset < target.instructions.indexOf(v.end)).toList();
            require(first.size() == 1 && grid.equals(first.getFirst().desc), "missing live grid local");
        } else {
            var args = Type.getArgumentTypes(handler.desc);
            require(args.length == 1 && args[0].equals(Type.getReturnType(handler.desc)), "invalid modifying handler");
            if (spec.annotation().equals(MODIFY)) {
                var options = Type.getArgumentTypes(call.desc);
                int pos = spec.argument();
                require(pos == -1 ? Collections.frequency(Arrays.asList(options), args[0]) == 1 :
                        pos < options.length && options[pos].equals(args[0]), "ambiguous or wrong argument binding");
            } else {
                require(args[0].equals(Type.getReturnType(call.desc)), "wrong expression return type");
            }
        }
        return call;
    }

    private static Map<String, String> shadow(ClassNode node, TrClass target, TrRemapper mapper) throws IOException {
        var result = new TreeMap<String, String>();
        for (var field : node.fields) {
            for (var a : annotations(field.visibleAnnotations, field.invisibleAnnotations)) {
                if (!a.desc.startsWith(MIXIN) && !a.desc.startsWith("Lcom/llamalad7/mixinextras/")) continue;
                require(a.desc.equals(SHADOW) && field.desc.equals("J") && field.name.matches("[A-Za-z_][A-Za-z_0-9]*")
                        && field.access == 2, "unsupported shadow");
                keys(a);
                var name = field.name;
                if (mapper != null) {
                    require(target.getField(name, field.desc) != null, "unknown shadow field");
                    name = mapper.mapFieldName(target.getName(), name, field.desc);
                }
                require(result.put(name, field.desc) == null, "duplicate mapped shadow");
                if (mapper != null)
                    System.out.println("FIELD\t"+node.name+"\t"+field.desc+"\t"+field.name+"\t"+name);
            }
        }
        return result;
    }

    private static void record(Map<String, String> rows, String key, String value) throws IOException {
        String other = rows.put(key, value);
        require(other == null || other.equals(value), "contradictory selector");
    }

    private static Map<String, String> selectors(ClassNode node, ClassNode mapped, ClassNode sdk,
                                                  TrEnvironment env) throws IOException {
        var target = env.getClass(sdk.name);
        var remapper = env.getRemapper();
        require(target != null && bindings(node, remapper).equals(bindings(mapped, null)),
                "mapped handler or literal selector mismatch: " + node.name);
        require(shadow(node, target, remapper).equals(shadow(mapped, target, null)), "unmapped shadow");
        var handlers = bindings(node, null);
        var rows = new TreeMap<String, String>();
        for (var handler : node.methods) {
            var s = handlers.get(handler.name + handler.desc);
            if (s == null) continue;
            if (s.annotation().equals(ACCESS)) {
                require(handler.desc.startsWith("()") && handler.desc.length() > 2 && !handler.desc.equals("()V"),
                        "not a getter");
                String desc = handler.desc.substring(2);
                var f = target.getField(s.key(), desc);
                require(f != null && (handler.access & 8) == (f.getAccess() & 8), "unknown/mismatched accessor field");
                record(rows, s.key(), remapper.mapFieldName(sdk.name, s.key(), desc) + ":" + remapper.mapDesc(desc));
            } else {
                var actual = targetMethod(sdk, s.key());
                var call = invocation(s, actual, handler, env);
                record(rows, s.key(), method(sdk.name, actual.name, actual.desc, remapper));
                record(rows, s.at(), method(call.owner, call.name, call.desc, remapper));
            }
        }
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
