import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

/**
 * Remaps SRG member names (fields, methods, and optional parameters) inside a compiled
 * Forge 1.8.9 bytecode JAR to MCP names without modifying descriptors or class structure.
 */
public final class RemapSrgJar {
    private static final long DETERMINISTIC_MTIME_MS = 315532800000L;
    private static final Pattern SRG_PARAM = Pattern.compile("^p_\\d+_\\d+_$");

    private RemapSrgJar() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 4 || args.length > 6) {
            System.err.println(
                "Usage: RemapSrgJar <input.jar> <output.jar> <fields.tsv> <methods.tsv> [params.tsv [ordinal_owners_out.txt]]"
            );
            System.exit(2);
        }
        Path inputJar = Path.of(args[0]);
        Path outputJar = Path.of(args[1]);
        Map<String, String> fields = loadTsv(Path.of(args[2]));
        Map<String, String> methods = loadTsv(Path.of(args[3]));
        Map<String, String> params =
            args.length >= 5 && !args[4].isEmpty() ? loadTsv(Path.of(args[4])) : Collections.emptyMap();
        Path ordinalOwnersOut = args.length == 6 && !args[5].isEmpty() ? Path.of(args[5]) : null;

        AtomicInteger classCount = new AtomicInteger();
        AtomicInteger fieldCount = new AtomicInteger();
        AtomicInteger methodCount = new AtomicInteger();
        AtomicInteger paramCount = new AtomicInteger();

        Remapper remapper = new Remapper() {
            @Override
            public String mapMethodName(String owner, String name, String descriptor) {
                String mapped = methods.get(name);
                if (mapped != null && !mapped.equals(name)) {
                    methodCount.incrementAndGet();
                    return mapped;
                }
                return name;
            }

            @Override
            public String mapInvokeDynamicMethodName(String name, String descriptor) {
                String mapped = methods.get(name);
                if (mapped != null && !mapped.equals(name)) {
                    methodCount.incrementAndGet();
                    return mapped;
                }
                return name;
            }

            @Override
            public String mapFieldName(String owner, String name, String descriptor) {
                String mapped = fields.get(name);
                if (mapped != null && !mapped.equals(name)) {
                    fieldCount.incrementAndGet();
                    return mapped;
                }
                return name;
            }
        };

        if (outputJar.getParent() != null) {
            Files.createDirectories(outputJar.getParent());
        }

        Set<String> seen = new HashSet<>();
        Set<String> modInternalNames = new HashSet<>();
        Set<String> ordinalOwners = new HashSet<>();
        try (JarFile jar = new JarFile(inputJar.toFile());
             JarOutputStream out = new JarOutputStream(Files.newOutputStream(outputJar))) {
            for (JarEntry entry : Collections.list(jar.entries())) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".class") || !seen.add(name)) {
                    continue;
                }
                modInternalNames.add(name.substring(0, name.length() - 6));
                byte[] raw;
                try (InputStream in = jar.getInputStream(entry)) {
                    raw = in.readAllBytes();
                }
                byte[] rewritten = remapClass(raw, remapper, params, paramCount, ordinalOwners);
                JarEntry dst = new JarEntry(name);
                dst.setTime(DETERMINISTIC_MTIME_MS);
                out.putNextEntry(dst);
                out.write(rewritten);
                out.closeEntry();
                classCount.incrementAndGet();
            }
        }

        if (ordinalOwnersOut != null) {
            if (ordinalOwnersOut.getParent() != null) {
                Files.createDirectories(ordinalOwnersOut.getParent());
            }
            java.util.List<String> externalOwners = new java.util.ArrayList<>();
            for (String owner : ordinalOwners) {
                if (!modInternalNames.contains(owner)) {
                    externalOwners.add(owner);
                }
            }
            Collections.sort(externalOwners);
            Files.write(ordinalOwnersOut, externalOwners, StandardCharsets.UTF_8);
        }

        System.out.println(
            "remapped_classes=" + classCount.get()
                + " remapped_methods=" + methodCount.get()
                + " remapped_fields=" + fieldCount.get()
                + " remapped_params=" + paramCount.get()
        );
    }

    private static byte[] remapClass(
        byte[] raw,
        Remapper remapper,
        Map<String, String> params,
        AtomicInteger paramCount,
        Set<String> ordinalOwners
    ) {
        ClassReader reader = new ClassReader(raw);
        ClassWriter writer = new ClassWriter(0);
        ClassVisitor paramVisitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions
            ) {
                MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (mv == null) {
                    return null;
                }
                Set<String> usedNames = new HashSet<>();
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    private String mapParamName(String rawName) {
                        if (params.isEmpty() || rawName == null || !SRG_PARAM.matcher(rawName).matches()) {
                            return rawName;
                        }
                        String mapped = params.get(rawName);
                        if (mapped == null || mapped.isEmpty() || !usedNames.add(mapped)) {
                            return rawName;
                        }
                        paramCount.incrementAndGet();
                        return mapped;
                    }

                    @Override
                    public void visitMethodInsn(
                        int opcode,
                        String owner,
                        String callName,
                        String callDescriptor,
                        boolean isInterface
                    ) {
                        if ("ordinal".equals(callName)
                            && "()I".equals(callDescriptor)
                            && owner != null
                            && !"java/lang/Enum".equals(owner)) {
                            ordinalOwners.add(owner);
                        }
                        super.visitMethodInsn(opcode, owner, callName, callDescriptor, isInterface);
                    }

                    @Override
                    public void visitParameter(String paramName, int accessFlags) {
                        super.visitParameter(mapParamName(paramName), accessFlags);
                    }

                    @Override
                    public void visitLocalVariable(
                        String varName,
                        String varDesc,
                        String varSig,
                        org.objectweb.asm.Label start,
                        org.objectweb.asm.Label end,
                        int index
                    ) {
                        super.visitLocalVariable(mapParamName(varName), varDesc, varSig, start, end, index);
                    }
                };
            }
        };
        ClassRemapper classRemapper = new ClassRemapper(paramVisitor, remapper);
        reader.accept(classRemapper, 0);
        return writer.toByteArray();
    }

    private static Map<String, String> loadTsv(Path path) throws IOException {
        Map<String, String> map = new HashMap<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            if (line.isEmpty()) {
                continue;
            }
            int tab = line.indexOf('\t');
            if (tab <= 0 || tab + 1 >= line.length()) {
                continue;
            }
            String key = line.substring(0, tab);
            String value = line.substring(tab + 1);
            if (!key.isEmpty() && !value.isEmpty()) {
                map.putIfAbsent(key, value);
            }
        }
        return map;
    }
}
