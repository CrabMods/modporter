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
public final class YarnSelectors {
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
            new ClassReader(stream).accept(out, ClassReader.SKIP_CODE);
        }
        require(name.equals(out.name + ".class"), "mismatched class name");
        return out;
    }

    private static String method(TrClass target, String key, TrRemapper remapper) throws IOException {
        TrMethod selected = null;
        for (var m : target.getMethods()) {
            if (!m.getName().equals(key) && !(m.getName() + m.getDesc()).equals(key)) continue;
            require(selected == null, "ambiguous injector selector");
            selected = m;
        }
        require(selected != null, "missing injector target " + key);
        String owner = target.getName(), desc = selected.getDesc();
        return "L" + remapper.map(owner) + ";" + remapper.mapMethodName(owner, selected.getName(), desc)
                + remapper.mapMethodDesc(desc);
    }

    private static String accessor(TrClass target, String key, MethodNode n, TrRemapper remapper) throws IOException {
        require(n.desc.startsWith("()") && n.desc.length() > 2 && !n.desc.equals("()V"), "not a getter");
        String desc = n.desc.substring(2);
        require(target.getField(key, desc) != null, "unknown accessor field " + key);
        return remapper.mapFieldName(target.getName(), key, desc) + ":" + remapper.mapDesc(desc);
    }

    private record Binding(String annotation, String key) {}

    // AP keys are literal strings under the legacy-refmap model. Their
    // enclosing method descriptors, on the other hand, must be remapped.
    // Compare *each* handler, even when multiple handlers share one AP key.
    private static Map<String, Binding> bindings(ClassNode node, TrRemapper mapper) throws IOException {
        for (var field : node.fields) {
            for (var n : annotations(field.visibleAnnotations, field.invisibleAnnotations)) {
                require(!n.desc.startsWith(MIXIN), "unsupported Mixin field annotation: " + n.desc);
            }
        }
        var result = new TreeMap<String, Binding>();
        for (var handler : node.methods) {
            for (var n : annotations(handler.visibleAnnotations, handler.invisibleAnnotations)) {
                if (!n.desc.startsWith(MIXIN)) continue;
                require(!Boolean.FALSE.equals(item(n, "remap")), "unsupported nonremapping handler");
                Object key;
                if (n.desc.equals(INJECT)) {
                    require(item(n, "target") == null, "unsupported alternate injection selector");
                    key = sole(n, "method");
                } else if (n.desc.equals(ACCESS)) {
                    key = item(n, "value");
                } else {
                    throw new IOException("unsupported Mixin handler annotation: " + n.desc);
                }
                require(key instanceof String s && !s.isBlank(), "nonliteral handler selector");
                String desc = mapper == null ? handler.desc : mapper.mapMethodDesc(handler.desc);
                require(result.put(handler.name + desc, new Binding(n.desc, (String) key)) == null,
                        "duplicate Mixin handler");
            }
        }
        require(!result.isEmpty(), "expected explicit Mixin selectors");
        return result;
    }

    private static Map<String, String> selectors(ClassNode node, ClassNode mapped, String owner,
                                                TrEnvironment env) throws IOException {
        var actual = env.getClass(owner);
        require(actual != null, "unresolved Mixin target: " + owner);
        var remapper = env.getRemapper();
        require(bindings(node, remapper).equals(bindings(mapped, null)),
                "mapped handler or literal selector mismatch: " + node.name);
        var source = bindings(node, null);
        var result = new TreeMap<String, String>();
        for (var handler : node.methods) {
            var row = source.get(handler.name + handler.desc);
            if (row == null) continue;
            String key = row.key();
            String value = row.annotation().equals(INJECT)
                    ? method(actual, key, remapper)
                    : accessor(actual, key, handler, remapper);
            String old = result.put(key, value);
            require(old == null || old.equals(value), "inconsistent selectors");
        }
        return result;
    }

    public static void main(String[] args) throws IOException {
        require(args.length == 4, "expected named Tiny v2, named API, named JAR and intermediary JAR");
        var lookup = TinyRemapper.newRemapper().threads(2)
                .withMappings(TinyUtils.createTinyMappingProvider(Path.of(args[0]), "named", "intermediary")).build();
        try (var source = new ZipFile(args[2]); var mapped = new ZipFile(args[3])) {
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
                require(env.getRemapper().map(owner).equals(target(transformed)),
                        "class target remapped incorrectly: " + node.name);
                for (var selected : selectors(node, transformed, owner, env).entrySet()) {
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
