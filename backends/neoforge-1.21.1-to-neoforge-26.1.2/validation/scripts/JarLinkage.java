import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.reflect.AccessFlag;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Static linkage and API-surface check of one JAR against an exact classpath (JDK 25 java.lang.classfile).
 *
 * Every class the JAR's bytecode names (constant-pool classes, super types, the types in its declared members'
 * descriptors and in method-type constants) must exist on the classpath, the JAR, its own jar-in-jar JARs or the
 * running JDK; every field and method reference must resolve by name and descriptor along the JVMS 5.4.3 lookup
 * order (class, superclasses, superinterfaces; Object for interface methods; signature-polymorphic MethodHandle and
 * VarHandle methods). Annotations, generic signatures, reflection, access checks and static/instance agreement are
 * not linkage and are not checked.
 *
 * Usage: java JarLinkage.java --jar <jar> --classpath-file <one path per line> --output <report.json>
 * Exit 0: everything resolves; 2: unresolved references; 1: error.
 */
public final class JarLinkage {
    private record Info(String name, String superName, List<String> interfaces, boolean isInterface,
                        Set<String> fields, Map<String, Integer> methods) {
    }

    private final List<Path> classpath = new ArrayList<>();
    private final Map<String, Path> jarIndex = new HashMap<>();
    private final Map<Path, ZipFile> openJars = new HashMap<>();
    private final Map<String, Optional<Info>> infos = new HashMap<>();
    private final Map<String, String> jdkPackages = new HashMap<>();
    private final FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            options.put(args[i], args[i + 1]);
        }
        Path jar = Path.of(required(options, "--jar")).toAbsolutePath().normalize();
        Path classpathFile = Path.of(required(options, "--classpath-file"));
        Path output = Path.of(required(options, "--output")).toAbsolutePath().normalize();
        if (Files.exists(output)) {
            throw new IllegalStateException("Linkage report already exists: " + output);
        }
        List<Path> entries = new ArrayList<>();
        for (String line : Files.readAllLines(classpathFile, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                entries.add(Path.of(line.trim()).toAbsolutePath().normalize());
            }
        }
        Path nestedDirectory = output.resolveSibling(output.getFileName() + ".jarjar");
        JarLinkage linkage = new JarLinkage();
        Map<String, Object> report = linkage.run(jar, entries, nestedDirectory);
        Files.writeString(output, Json.write(report) + "\n", StandardCharsets.UTF_8);
        System.out.println("passed=" + report.get("passed") + " unresolved=" + ((List<?>) report.get("unresolved")).size());
        System.exit(Boolean.TRUE.equals(report.get("passed")) ? 0 : 2);
    }

    private static String required(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + name);
        }
        return value;
    }

    private Map<String, Object> run(Path jar, List<Path> entries, Path nestedDirectory) throws IOException {
        List<Map<String, Object>> classpathEvidence = new ArrayList<>();
        // The JAR first, then its jar-in-jar JARs (FML loads them beside it), then the exact classpath.
        List<Path> nested = extractNested(jar, nestedDirectory);
        List<Path> order = new ArrayList<>();
        order.add(jar);
        order.addAll(nested);
        order.addAll(entries);
        for (Path entry : order) {
            if (!Files.exists(entry)) {
                throw new IllegalStateException("Classpath entry does not exist: " + entry);
            }
            classpath.add(entry);
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("path", entry.toString());
            evidence.put("role", entry.equals(jar) ? "jar" : nested.contains(entry) ? "jar-in-jar" : "classpath");
            if (Files.isRegularFile(entry)) {
                evidence.put("sha256", sha256(entry));
                ZipFile zip = new ZipFile(entry.toFile());
                openJars.put(entry, zip);
                zip.stream().map(ZipEntry::getName).filter(n -> n.endsWith(".class") && !n.startsWith("META-INF/"))
                    .forEach(n -> jarIndex.putIfAbsent(n.substring(0, n.length() - 6), entry));
            } else {
                evidence.put("directory", true);
            }
            classpathEvidence.add(evidence);
        }
        indexJdk();

        Set<String> missingClasses = new TreeSet<>();
        Map<String, Map<String, Object>> unresolved = new TreeMap<>();
        int classes = 0;
        int classReferences = 0;
        int fieldReferences = 0;
        int methodReferences = 0;
        int interfaceMethodReferences = 0;
        int publicTypes = 0;
        int publicMembers = 0;
        Set<String> apiTypes = new TreeSet<>();
        ZipFile library = openJars.get(jar);
        List<String> names = library.stream().map(ZipEntry::getName)
            .filter(n -> n.endsWith(".class") && !n.startsWith("META-INF/") && !n.endsWith("module-info.class"))
            .sorted().toList();
        for (String entryName : names) {
            String className = entryName.substring(0, entryName.length() - 6);
            ClassModel model = ClassFile.of().parse(read(library, entryName));
            classes++;
            boolean publicType = model.flags().has(AccessFlag.PUBLIC);
            if (publicType) {
                publicTypes++;
            }
            List<String> required = new ArrayList<>();
            model.superclass().ifPresent(s -> required.add(s.asInternalName()));
            model.interfaces().forEach(i -> required.add(i.asInternalName()));
            for (FieldModel field : model.fields()) {
                List<String> types = descriptorTypes(field.fieldType().stringValue());
                required.addAll(types);
                if (publicType && (field.flags().has(AccessFlag.PUBLIC) || field.flags().has(AccessFlag.PROTECTED))) {
                    publicMembers++;
                    apiTypes.addAll(types);
                }
            }
            for (MethodModel method : model.methods()) {
                List<String> types = descriptorTypes(method.methodType().stringValue());
                required.addAll(types);
                if (publicType && (method.flags().has(AccessFlag.PUBLIC) || method.flags().has(AccessFlag.PROTECTED))) {
                    publicMembers++;
                    apiTypes.addAll(types);
                }
            }
            for (String type : required) {
                classReferences++;
                if (info(type).isEmpty()) {
                    missingClasses.add(type);
                    record(unresolved, className, "class", type, "", "", "class not on the classpath");
                }
            }
            for (PoolEntry entry : model.constantPool()) {
                if (entry instanceof ClassEntry classEntry) {
                    String type = elementType(classEntry.asInternalName());
                    if (type == null) {
                        continue;
                    }
                    classReferences++;
                    if (info(type).isEmpty()) {
                        missingClasses.add(type);
                        record(unresolved, className, "class", type, "", "", "class not on the classpath");
                    }
                } else if (entry instanceof MethodTypeEntry methodType) {
                    for (String type : descriptorTypes(methodType.descriptor().stringValue())) {
                        classReferences++;
                        if (info(type).isEmpty()) {
                            missingClasses.add(type);
                            record(unresolved, className, "class", type, "", "", "class not on the classpath");
                        }
                    }
                } else if (entry instanceof MemberRefEntry member) {
                    String owner = member.owner().asInternalName();
                    String name = member.name().stringValue();
                    String descriptor = member.type().stringValue();
                    String kind;
                    String failure;
                    if (member instanceof FieldRefEntry) {
                        fieldReferences++;
                        kind = "field";
                        failure = resolveField(owner, name, descriptor);
                    } else if (member instanceof InterfaceMethodRefEntry) {
                        interfaceMethodReferences++;
                        kind = "interface-method";
                        failure = resolveMethod(owner, name, descriptor, true);
                    } else if (member instanceof MethodRefEntry) {
                        methodReferences++;
                        kind = "method";
                        failure = resolveMethod(owner, name, descriptor, false);
                    } else {
                        continue;
                    }
                    for (String type : descriptorTypes(descriptor)) {
                        classReferences++;
                        if (info(type).isEmpty()) {
                            missingClasses.add(type);
                            record(unresolved, className, "class", type, "", "", "class not on the classpath");
                        }
                    }
                    if (failure != null) {
                        record(unresolved, className, kind, owner, name, descriptor, failure);
                    }
                }
            }
        }
        for (ZipFile zip : openJars.values()) {
            zip.close();
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", "modporter.jar-linkage.v1");
        report.put("jar", Map.of("path", jar.toString(), "sha256", sha256(jar)));
        report.put("jdk", Map.of("version", System.getProperty("java.version"), "home", System.getProperty("java.home")));
        report.put("classpath", classpathEvidence);
        report.put("classesChecked", classes);
        report.put("classReferences", classReferences);
        report.put("fieldReferences", fieldReferences);
        report.put("methodReferences", methodReferences);
        report.put("interfaceMethodReferences", interfaceMethodReferences);
        report.put("publicTypes", publicTypes);
        report.put("publicMembers", publicMembers);
        report.put("apiSignatureTypes", apiTypes.size());
        report.put("missingClasses", new ArrayList<>(missingClasses));
        report.put("unresolved", new ArrayList<>(unresolved.values()));
        report.put("notChecked", List.of("annotations", "generic signatures", "reflection and string lookups",
            "access checks", "static/instance agreement", "mixins and access transformers"));
        report.put("passed", unresolved.isEmpty() && classes > 0);
        return report;
    }

    private static void record(Map<String, Map<String, Object>> unresolved, String from, String kind, String owner,
                               String name, String descriptor, String reason) {
        String key = kind + " " + owner + "." + name + descriptor + " <- " + from;
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("from", from);
        value.put("kind", kind);
        value.put("owner", owner);
        value.put("name", name);
        value.put("descriptor", descriptor);
        value.put("reason", reason);
        unresolved.putIfAbsent(key, value);
    }

    private String resolveField(String owner, String name, String descriptor) {
        String type = elementType(owner);
        if (type == null || owner.startsWith("[")) {
            return "field reference on an array or primitive type";
        }
        Optional<Info> start = info(type);
        if (start.isEmpty()) {
            return "owner class not on the classpath";
        }
        Set<String> missing = new TreeSet<>();
        return findField(start.get(), name + ":" + descriptor, new HashSet<>(), missing) ? null
            : missing.isEmpty() ? "no such field" : "no such field (hierarchy incomplete: " + missing + ")";
    }

    private boolean findField(Info info, String key, Set<String> seen, Set<String> missing) {
        if (!seen.add(info.name())) {
            return false;
        }
        if (info.fields().contains(key)) {
            return true;
        }
        for (String parent : info.interfaces()) {
            Optional<Info> next = info(parent);
            if (next.isEmpty()) {
                missing.add(parent);
            } else if (findField(next.get(), key, seen, missing)) {
                return true;
            }
        }
        if (info.superName() != null) {
            Optional<Info> next = info(info.superName());
            if (next.isEmpty()) {
                missing.add(info.superName());
            } else {
                return findField(next.get(), key, seen, missing);
            }
        }
        return false;
    }

    private String resolveMethod(String owner, String name, String descriptor, boolean interfaceMethod) {
        String key = name + descriptor;
        if (owner.startsWith("[")) {
            // Array types have Object's methods and a public clone().
            return name.equals("clone") || info("java/lang/Object").map(o -> o.methods().containsKey(key)).orElse(false)
                ? null : "no such array method";
        }
        Optional<Info> start = info(owner);
        if (start.isEmpty()) {
            return "owner class not on the classpath";
        }
        if (start.get().isInterface() != interfaceMethod) {
            return interfaceMethod ? "interface method reference to a class" : "method reference to an interface";
        }
        Set<String> missing = new TreeSet<>();
        if (!interfaceMethod) {
            for (Optional<Info> k = start; k.isPresent(); ) {
                Info current = k.get();
                if (current.methods().containsKey(key) || signaturePolymorphic(current, name)) {
                    return null;
                }
                if (current.superName() == null) {
                    break;
                }
                Optional<Info> next = info(current.superName());
                if (next.isEmpty()) {
                    missing.add(current.superName());
                }
                k = next;
            }
        } else {
            if (start.get().methods().containsKey(key)) {
                return null;
            }
            Optional<Info> object = info("java/lang/Object");
            if (object.isPresent() && object.get().methods().containsKey(key)
                    && (object.get().methods().get(key) & ClassFile.ACC_PUBLIC) != 0) {
                return null;
            }
        }
        if (findInterfaceMethod(start.get(), key, new HashSet<>(), missing)) {
            return null;
        }
        return missing.isEmpty() ? "no such method" : "no such method (hierarchy incomplete: " + missing + ")";
    }

    /** Superinterface methods of a class or interface and of its superclasses (maximally-specific candidates). */
    private boolean findInterfaceMethod(Info info, String key, Set<String> seen, Set<String> missing) {
        if (!seen.add(info.name())) {
            return false;
        }
        for (String parent : info.interfaces()) {
            Optional<Info> next = info(parent);
            if (next.isEmpty()) {
                missing.add(parent);
                continue;
            }
            Integer flags = next.get().methods().get(key);
            if (flags != null && (flags & (ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC)) == 0) {
                return true;
            }
            if (findInterfaceMethod(next.get(), key, seen, missing)) {
                return true;
            }
        }
        if (info.superName() != null) {
            Optional<Info> next = info(info.superName());
            if (next.isEmpty()) {
                missing.add(info.superName());
            } else {
                return findInterfaceMethod(next.get(), key, seen, missing);
            }
        }
        return false;
    }

    private static boolean signaturePolymorphic(Info info, String name) {
        if (!info.name().equals("java/lang/invoke/MethodHandle") && !info.name().equals("java/lang/invoke/VarHandle")) {
            return false;
        }
        for (Map.Entry<String, Integer> method : info.methods().entrySet()) {
            if (method.getKey().startsWith(name + "(") && (method.getValue() & ClassFile.ACC_NATIVE) != 0
                    && (method.getValue() & ClassFile.ACC_VARARGS) != 0) {
                return true;
            }
        }
        return false;
    }

    private Optional<Info> info(String name) {
        Optional<Info> cached = infos.get(name);
        if (cached != null) {
            return cached;
        }
        Optional<Info> parsed = Optional.empty();
        try {
            byte[] bytes = classBytes(name);
            if (bytes != null) {
                ClassModel model = ClassFile.of().parse(bytes);
                Set<String> fields = new HashSet<>();
                model.fields().forEach(f -> fields.add(f.fieldName().stringValue() + ":" + f.fieldType().stringValue()));
                Map<String, Integer> methods = new HashMap<>();
                model.methods().forEach(m -> methods.put(m.methodName().stringValue() + m.methodType().stringValue(),
                    m.flags().flagsMask()));
                parsed = Optional.of(new Info(name, model.superclass().map(ClassEntry::asInternalName).orElse(null),
                    model.interfaces().stream().map(ClassEntry::asInternalName).toList(),
                    model.flags().has(AccessFlag.INTERFACE), fields, methods));
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        infos.put(name, parsed);
        return parsed;
    }

    private byte[] classBytes(String name) throws IOException {
        Path jar = jarIndex.get(name);
        if (jar != null) {
            return read(openJars.get(jar), name + ".class");
        }
        for (Path entry : classpath) {
            if (Files.isDirectory(entry)) {
                Path file = entry.resolve(name + ".class");
                if (Files.isRegularFile(file)) {
                    return Files.readAllBytes(file);
                }
            }
        }
        int slash = name.lastIndexOf('/');
        String module = jdkPackages.get(slash < 0 ? "" : name.substring(0, slash).replace('/', '.'));
        if (module != null) {
            Path file = jrt.getPath("/modules", module, name + ".class");
            if (Files.isRegularFile(file)) {
                return Files.readAllBytes(file);
            }
        }
        return null;
    }

    private void indexJdk() throws IOException {
        try (var packages = Files.list(jrt.getPath("/packages"))) {
            for (Path packageDirectory : packages.toList()) {
                try (var modules = Files.list(packageDirectory)) {
                    modules.findFirst().ifPresent(m -> jdkPackages.put(packageDirectory.getFileName().toString(),
                        m.getFileName().toString()));
                }
            }
        }
    }

    private static List<Path> extractNested(Path jar, Path directory) throws IOException {
        List<Path> nested = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().filter(e -> e.getName().startsWith("META-INF/jarjar/")
                    && e.getName().endsWith(".jar")).sorted((a, b) -> a.getName().compareTo(b.getName())).toList()) {
                Files.createDirectories(directory);
                Path target = directory.resolve(Path.of(entry.getName()).getFileName().toString());
                try (InputStream input = zip.getInputStream(entry)) {
                    Files.copy(input, target);
                }
                nested.add(target.toAbsolutePath().normalize());
            }
        }
        return nested;
    }

    private static byte[] read(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        try (InputStream input = zip.getInputStream(entry)) {
            return input.readAllBytes();
        }
    }

    /** The class (internal name) of a field or array type, or null for primitives. */
    private static String elementType(String type) {
        String element = type;
        while (element.startsWith("[")) {
            element = element.substring(1);
        }
        if (element.startsWith("L") && element.endsWith(";")) {
            return element.substring(1, element.length() - 1);
        }
        if (type.startsWith("[")) {
            return null;
        }
        return element.length() == 1 ? null : element;
    }

    private static List<String> descriptorTypes(String descriptor) {
        List<String> types = new ArrayList<>();
        for (int i = 0; i < descriptor.length(); i++) {
            if (descriptor.charAt(i) == 'L') {
                int end = descriptor.indexOf(';', i);
                types.add(descriptor.substring(i + 1, end));
                i = end;
            }
        }
        return types;
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            for (int read; (read = input.read(buffer)) > 0; ) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** Minimal JSON writer for the report's maps, lists, strings, numbers and booleans. */
    private static final class Json {
        static String write(Object value) {
            StringBuilder out = new StringBuilder();
            write(value, out, 0);
            return out.toString();
        }

        private static void write(Object value, StringBuilder out, int indent) {
            if (value instanceof Map<?, ?> map) {
                out.append("{");
                int index = 0;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    out.append(index++ == 0 ? "\n" : ",\n").append("  ".repeat(indent + 1));
                    string(String.valueOf(entry.getKey()), out);
                    out.append(": ");
                    write(entry.getValue(), out, indent + 1);
                }
                out.append(map.isEmpty() ? "}" : "\n" + "  ".repeat(indent) + "}");
            } else if (value instanceof List<?> list) {
                out.append("[");
                for (int i = 0; i < list.size(); i++) {
                    out.append(i == 0 ? "\n" : ",\n").append("  ".repeat(indent + 1));
                    write(list.get(i), out, indent + 1);
                }
                out.append(list.isEmpty() ? "]" : "\n" + "  ".repeat(indent) + "]");
            } else if (value instanceof Number || value instanceof Boolean) {
                out.append(value);
            } else {
                string(String.valueOf(value), out);
            }
        }

        private static void string(String value, StringBuilder out) {
            out.append('"');
            for (char c : value.toCharArray()) {
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            out.append(String.format("\\u%04x", (int) c));
                        } else {
                            out.append(c);
                        }
                    }
                }
            }
            out.append('"');
        }
    }
}
