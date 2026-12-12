package com.modporter.rules.forge1182to1192;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import static com.modporter.rules.forge1182to1192.HistoricalBiomeStrictJson.NumberToken;

/**
 * Class-loader files are not game asset/data entries. Admit a closed packaging surface:
 * one javafml descriptor, one client configuration and its matching, generated old reference
 * map. Never put the old reference map in the target. No claim about target injection behavior.
 */
final class MixinBootstrapResources {
    private static final String DESCRIPTOR = "META-INF/mods.toml";
    private static final String PACK = "pack.mcmeta";
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
    private final String config, owner, map;
    private String target, selector;
    private byte[] original;

    private MixinBootstrapResources(String config, String owner, String map) {
        this.config = config;
        this.owner = owner;
        this.map = map;
    }

    String config() { return config; }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Unverified mixin bootstrap resources");
    }

    private static Map<String,Object> json(byte[] bytes) throws Exception {
        require(bytes != null && bytes.length <= 131072);
        return HistoricalBiomeStrictJson.parseObject(bytes);
    }

    private static String name(Object value, String form) {
        require(value instanceof String s && s.length() <= 192 && s.matches(form));
        return (String)value;
    }

    static MixinBootstrapResources bind(Path root, Map<String,byte[]> source) throws Exception {
        var mod = GeneratedBlockGraph.declaration(source.get(DESCRIPTOR));
        require(!mod.containsKey("logoFile"));
        String id = mod.get("modId");
        String config = "mixins." + id + ".json";
        String refmap = "mixins." + id + ".refmap.json";
        require(source.keySet().equals(Set.of(PACK, DESCRIPTOR, config)));
        var payload = json(source.get(config));
        require(payload.keySet().equals(Set.of("required", "minVersion", "package", "refmap",
                "compatibilityLevel", "mixins", "client", "injectors")));
        require(Boolean.TRUE.equals(payload.get("required")) && "0.8".equals(payload.get("minVersion"))
                && Set.of("JAVA_8", "JAVA_17").contains(payload.get("compatibilityLevel"))
                && refmap.equals(payload.get("refmap")) && List.of().equals(payload.get("mixins"))
                && Map.of("defaultRequire", new NumberToken("1")).equals(payload.get("injectors")));
        String pkg = name(payload.get("package"), "[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+");
        require(payload.get("client") instanceof List<?> clients && clients.size() == 1);
        String simple = name(((List<?>)payload.get("client")).get(0), "[A-Za-z_][A-Za-z0-9_]*");
        String owner = pkg.replace('.', '/') + "/" + simple;
        GeneratedPackArtifacts.read(root.resolve("src/main/java/" + owner + ".java"), 524288);

        // The two JARs and exact reviewed build digest, not regex alone, are mandatory.
        String script = GeneratedPackArtifacts.lines(GeneratedPackArtifacts.read(root.resolve("build.gradle"), 524288));
        String quotedMap = Pattern.quote("'" + refmap + "'");
        String quotedConfig = Pattern.quote("'" + config + "'");
        var section = Pattern.compile("(?m)^mixin[ \\t]*\\{\\s*add\\s+sourceSets\\.main,\\s*" + quotedMap
                + "\\s+config\\s+" + quotedConfig + "\\s*}[ \\t]*$").matcher(script);
        require(section.find() && !section.find() &&
                script.lines().filter(s -> s.strip().startsWith("mixin")).count() == 1);
        return new MixinBootstrapResources(config, owner, refmap);
    }

    /** Bind the release class identity and the annotation selectors. Never execute it. */
    void observe(String path, byte[] bytes) {
        if (!path.equals(owner + ".class")) return;
        original = bytes;
        var reader = new ClassReader(bytes);
        require(reader.getClassName().equals(owner));
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return MIXIN.equals(descriptor) ? single("value", true) : null;
            }

            @Override public MethodVisitor visitMethod(int flags, String method, String descriptor,
                                                        String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public AnnotationVisitor visitAnnotation(String d, boolean visible) {
                        return INJECT.equals(d) ? single("method", false) : null;
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    void checkReturn(Path root, String[] fields) throws Exception {
        MixinReturnBinding.check(root, fields, owner, original, target, selector, map);
    }

    private AnnotationVisitor single(String field, boolean type) {
        return new AnnotationVisitor(Opcodes.ASM9) {
            @Override public AnnotationVisitor visitArray(String key) {
                if (!field.equals(key)) return null;
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override public void visit(String ignored, Object value) {
                        if (type) {
                            require(target == null && value instanceof Type t && t.getSort() == Type.OBJECT);
                            target = name(((Type)value).getDescriptor(), "Lnet/minecraft/(?:[A-Za-z0-9_$/]+);");
                        } else {
                            require(selector == null);
                            selector = name(value, "[A-Za-z_][A-Za-z0-9_]*\\(\\)[ZBCSIJFD]");
                        }
                    }
                };
            }
        };
    }

    GeneratedPackArtifacts.Edit review(Map<String,byte[]> source, Map<String,byte[]> release,
                                        Map<String,byte[]> staged) throws Exception {
        require(target != null && selector != null);
        require(release.keySet().equals(Set.of(PACK, DESCRIPTOR, config, map)));
        require(staged.keySet().equals(source.keySet()));
        for (String key : staged.keySet()) {
            require(Arrays.equals(staged.get(key), release.get(key)));
            if (!key.equals(PACK)) require(Arrays.equals(staged.get(key), source.get(key)));
        }
        var mapping = json(release.get(map));
        require(mapping.keySet().equals(Set.of("mappings", "data")));
        Object raw = mapping.get("mappings");
        require(raw instanceof Map<?,?> table && table.keySet().equals(Set.of(owner)));
        require(Map.of("searge", raw).equals(mapping.get("data")));
        Object entry = ((Map<?,?>)raw).get(owner);
        require(entry instanceof Map<?,?> values && values.keySet().equals(Set.of(selector)));
        String descriptor = selector.substring(selector.indexOf('('));
        name(((Map<?,?>)entry).get(selector), Pattern.quote(target) + "m_[0-9]+_" + Pattern.quote(descriptor));
        return GeneratedBlockGraph.bootstrap(staged.get(PACK), source.get(PACK));
    }
}
