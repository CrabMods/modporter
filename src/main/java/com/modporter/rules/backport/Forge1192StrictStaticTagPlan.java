package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Closed Java 17 producer stencil. This does not recognize arbitrary providers,
 * infer validation from a command line, or issue native evidence. The route must
 * prove both staged sides and enforce the separate exact owner receipt before copy.
 */
final class Forge1192StrictStaticTagPlan {
    private static final String MODERN = "net.minecraft.core.registries.Registries";
    private static final String TARGET = "net.minecraft.core.Registry";
    private static final String TAG = "net.minecraft.tags.TagKey";
    private static final String KEY = "net.minecraft.resources.ResourceKey";
    private static final String ID = "net.minecraft.resources.ResourceLocation";
    private static final String EVENT = "net.minecraftforge.data.event.GatherDataEvent";
    private static final String HELPER = "net.minecraftforge.common.data.ExistingFileHelper";
    private static final String FUTURE = "java.util.concurrent.CompletableFuture";
    private static final String LOOKUP = "net.minecraft.data.registries.VanillaRegistries";
    private static final String PACK = "net.minecraft.data.PackOutput";
    private static final String PROVIDER = "net.minecraft.data.tags.TagsProvider";
    private static final String GENERATOR = "net.minecraft.data.DataGenerator";
    private static final String HOLDER = "net.minecraft.core.HolderLookup.Provider";

    enum Role {
        ENCHANTMENT("net.minecraft.world.item.enchantment.Enchantment"),
        BLOCK_ENTITY_TYPE("net.minecraft.world.level.block.entity.BlockEntityType<?>");
        final String type;
        Role(String type) { this.type = type; }
    }
    record TagOutput(String path, String required, String optional) { }
    record Draft(String file, String originalSha, String source, String staged, String binaryName,
                 List<TagOutput> outputs, List<Probe> original, List<Probe> target) {
        Draft { outputs = List.copyOf(outputs); original = List.copyOf(original); target = List.copyOf(target); }
        void requireExactCompilerProof(Result oldSide, Result newSide) {
            check(oldSide.exactJavaSourceHashes().equals(Map.of(file, originalSha))
               && newSide.exactJavaSourceHashes().equals(Map.of(file, digest(staged)))
               && oldSide.proven().stream().map(p -> p.site()).toList().equals(original)
               && newSide.proven().stream().map(p -> p.site()).toList().equals(target),
                 "Exact original and target native owners were not certified");
        }
    }

    private static final String TOKEN = "[A-Za-z_$][A-Za-z0-9_$]*";
    private static final String NAME = "[a-z0-9_.-]+";
    private static final String PATH = "[a-z0-9_./-]+";
    private static final Pattern HEADER = Pattern.compile("\\Apackage (?<pkg>" + TOKEN + "(?:\\." + TOKEN + ")*);\\R"
        + "public final class (?<owner>" + TOKEN + ") extends " + Pattern.quote(PROVIDER) + "<(?<type>[^\\r\\n]+)> \\{\\R");

    static Draft plan(String file, String source) {
        check(source.length() <= 32_768 && !source.contains("\\") && !source.contains("\r"), "Unavailable closed static-tag source grammar");
        Matcher h = HEADER.matcher(source);
        check(h.find(), "Provider class is not the closed final direct form");
        String pkg = h.group("pkg"), owner = h.group("owner");
        check(file.equals("src/main/java/" + pkg.replace('.', '/') + "/" + owner + ".java"), "Provider type/path differs");
        Role role = null;
        for (Role candidate : Role.values()) if (candidate.type.equals(h.group("type"))) role = candidate;
        check(role != null, "Only attested built-in ENCHANTMENT and BLOCK_ENTITY_TYPE roles are supported");
        String modernRole = MODERN + "." + role.name();
        Pattern body = Pattern.compile(Pattern.quote(
            "  private " + owner + "(" + PACK + " output, String modId, " + HELPER + " helper) {\n" +
            "    super(output, " + modernRole + ", " + FUTURE + ".completedFuture(" + LOOKUP + ".createLookup()), modId, helper);\n" +
            "  }\n" +
            "  static void register(" + EVENT + " event) {\n" +
            "    if (!event.includeServer()) return;\n" +
            "    event.getGenerator().addProvider(true, new " + owner + "(event.getGenerator().getPackOutput(), ")
            + "\"(?<ns>" + NAME + ")\"" + Pattern.quote(", event.getExistingFileHelper()));\n" +
            "  }\n" +
            "  @Override protected void addTags(" + HOLDER + " unused) {\n")
            + "(?<entries>[^}]+)" + Pattern.quote("  }\n}\n") + "\\z");
        Matcher b = body.matcher(source);
        check(b.find(h.end()) && b.start() == h.end(), "Unknown callback/future/parent/helper or registration shape");
        String ns = b.group("ns");
        check(!ns.equals(".") && !ns.equals(".."), "Unsafe static-tag namespace");
        String createTag = "    tag(" + TAG + ".create(" + modernRole + ", new " + ID + "(\"" + ns + "\", \"";
        String createElement = "\"))).add(" + KEY + ".create(" + modernRole + ", new " + ID + "(\"minecraft\", \"";
        Pattern entry = Pattern.compile(Pattern.quote(createTag) + "(?<name>" + PATH + ")" + Pattern.quote(createElement)
            + "(?<value>" + PATH + ")" + Pattern.quote("\")))") + "(?:"
            + Pattern.quote(".addOptional(new " + ID + "(\"" + ns + "\", \"") + "(?<optional>" + PATH + ")" + Pattern.quote("\"))")
            + ")?" + Pattern.quote(";\n"));
        List<String> names = new ArrayList<>();
        List<TagOutput> outputs = new ArrayList<>();
        String entries = b.group("entries");
        Matcher e = entry.matcher(entries);
        int at = 0;
        while (e.find()) {
            check(at == e.start() && !names.contains(e.group("name")), "Overlapping/opaque tag callback");
            for (String group : List.of("name","value","optional")) {
                String id = e.group(group);
                if (id != null) check(java.util.Arrays.stream(id.split("/", -1))
                    .noneMatch(token -> token.isEmpty() || token.equals(".") || token.equals("..")), "Unsafe static-tag resource component");
            }
            names.add(e.group("name"));
            String tagPath="data/" + ns + "/tags/" + role.name().toLowerCase(java.util.Locale.ROOT) + "/" + e.group("name") + ".json";
            outputs.add(new TagOutput(tagPath, "minecraft:" + e.group("value"),
                e.group("optional") == null ? null : ns + ":" + e.group("optional")));
            at = e.end();
        }
        check(at == entries.length() && !names.isEmpty() && names.size() <= 32, "Callback is not a closed static typed tag stencil");

        String oldRegistry = TARGET + "." + role.name();
        String oldKey = oldRegistry + "_REGISTRY";
        String rendered = source.substring(0, h.end()) +
            "  private " + owner + "(" + GENERATOR + " generator, String modId, " + HELPER + " helper) {\n" +
            "    super(generator, " + oldRegistry + ", modId, helper);\n" +
            "  }\n" +
            "  static void register(" + EVENT + " event) {\n" +
            "    if (!event.includeServer()) return;\n" +
            "    " + HELPER + " helper = event.getExistingFileHelper();\n" +
            "    if (!event.validate() || helper == null || !helper.isEnabled()) throw new IllegalStateException(\"Native static-tag validation required\");\n" +
            "    event.getGenerator().addProvider(true, new " + owner + "(event.getGenerator(), \"" + ns + "\", helper));\n" +
            "  }\n" +
            "  @Override protected void addTags() {\n" +
            entries.replace(modernRole, oldKey) + "  }\n}\n";
        var oldProof = new ArrayList<Probe>();
        fields(oldProof, file, source, modernRole, MODERN, role.name());
        methods(oldProof, file, source, LOOKUP + ".createLookup", LOOKUP, "createLookup", true);
        methods(oldProof, file, source, "event.getExistingFileHelper", EVENT, "getExistingFileHelper", false);
        allMethods(oldProof, file, source, TAG + ".create", TAG, "create", "net.minecraft.resources.ResourceKey", ID);
        allMethods(oldProof, file, source, KEY + ".create", KEY, "create", "net.minecraft.resources.ResourceKey", ID);
        var newProof = new ArrayList<Probe>();
        fields(newProof, file, rendered, oldRegistry, TARGET, role.name(), "_REGISTRY");
        fields(newProof, file, rendered, oldKey, TARGET, role.name() + "_REGISTRY");
        methods(newProof, file, rendered, "event.validate", EVENT, "validate", false);
        methods(newProof, file, rendered, "helper.isEnabled", HELPER, "isEnabled", false);
        methods(newProof, file, rendered, "event.getExistingFileHelper", EVENT, "getExistingFileHelper", false);
        allMethods(newProof, file, rendered, TAG + ".create", TAG, "create", "net.minecraft.resources.ResourceKey", ID);
        allMethods(newProof, file, rendered, KEY + ".create", KEY, "create", "net.minecraft.resources.ResourceKey", ID);
        return new Draft(file, digest(source), source, rendered, pkg + "." + owner, outputs, oldProof, newProof);
    }

    private static void fields(List<Probe> probes, String file, String src, String match, String owner, String field, String... wrongSuffix) {
        for (int at = src.indexOf(match); at >= 0; at = src.indexOf(match, at + match.length())) {
            if (wrongSuffix.length == 0 || !src.startsWith(wrongSuffix[0], at + match.length()))
                probes.add(Probe.qualifiedStaticField(file, digest(src), at, match, owner, field));
        }
    }
    private static void allMethods(List<Probe> probes, String file, String src, String match, String owner, String name, String... params) {
        for (int at = src.indexOf(match); at >= 0; at = src.indexOf(match, at + match.length()))
            probes.add(Probe.qualifiedStatic(file, digest(src), at, match, owner, name, List.of(params)));
    }
    private static void methods(List<Probe> probes, String file, String src, String match, String owner, String name, boolean isStatic, String... params) {
        int at = src.indexOf(match);
        check(at >= 0 && src.indexOf(match, at + match.length()) < 0, "Ambiguous native tag source token");
        probes.add(new Probe(file, digest(src), at, at + match.length(), match, owner, name, true, isStatic, List.of(params), isStatic));
    }
    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
    static String digest(String source) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new AssertionError(ex); }
    }
}
