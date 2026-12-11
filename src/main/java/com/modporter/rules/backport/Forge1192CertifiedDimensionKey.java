package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.SpanProof;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compiler-certified profiles, usable only by explicitly configured reviewed routes.
 * A draft is never permission to write. Modern and legacy compiler proofs for
 * the exact proposed field/method spans are both required to obtain the edit.
 */
public final class Forge1192CertifiedDimensionKey {
    private static final String MODERN_FIXTURE_JAR = "7b1b0a438bd92e606e9507dbf20f22b6bf68864d0ce557de7685ef7c2033a4a4";
    private static final String LEGACY_NAMED_JAR = "7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53";
    public enum Profile {
        PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,
        PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY,
        PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY
    }
    private static final String NOMINAL_MODERN_JAR = "a3867aa961f733381549b9aaa0b0ad62ab821187645f275ddad6c742284d80cf";
    private static final String NOMINAL_TARGET_DFU = "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d";
    private static final List<String> WORLDGEN_MODERN_CLASSPATH = List.of(
        "c512f99afce95de5463b119f26d53fdf4e82d1195ef8c6d1d1bff90751fa3f8f",
        "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef",
        "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7");
    private static final List<String> WORLDGEN_TARGET_CLASSPATH = List.of(
        "7e120a948169b591af56e2dd0ba95596f4c817bd2085642b1a566f5481b8c8bf",
        "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d",
        "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7");
    private static final String ACCESS = "net.minecraft.core.RegistryAccess";
    private static final String CODEC = "com.mojang.serialization.Codec";
    private static final String NOMINAL_MODERN_DFU = "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef";
    private static final List<String> MODERN_CLASS_PATH = List.of(
        MODERN_FIXTURE_JAR,
        "9578bf2a1700cf20d21746a2ee89e57ba1abbd37fa9feda68ff5e9a28473a7f9",
        "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef",
        "a42edc9cab792e39fe39bb94f3fca655ed157ff87a8af78e1d6ba5b07c4a00ab",
        "0cdd163ce3598a20fc04eee71b140b24f6f2a3b35f0a499dbbdd9852e83fbfaf");
    private static final List<String> LEGACY_CLASS_PATH = List.of(LEGACY_NAMED_JAR);
    private static final String ROOT = "src/main/java";
    private static final String MODERN_IMPORT = "import net.minecraft.core.registries.Registries;";
    private static final String MODERN_OWNER = "net.minecraft.core.registries.Registries";
    private static final String LEGACY_OWNER = "net.minecraft.core.Registry";
    private static final String KEY_FACTORY = "ResourceKey.create";
    private static final String MODERN_KEY = "Registries.DIMENSION";
    private static final String LEGACY_KEY = "net.minecraft.core.Registry.DIMENSION_REGISTRY";
    private static final String RESOURCE_KEY = "net.minecraft.resources.ResourceKey";
    private static final List<String> CREATE_ERASURE = List.of(RESOURCE_KEY, "net.minecraft.resources.ResourceLocation");
    // A narrowly predictable contiguous call. Unknown/unusual or multi-role inputs stay untouched.
    private static final Pattern ROLE = Pattern.compile("\\b(ResourceKey\\.create)\\(\\s*(Registries\\.DIMENSION)\\s*,");
    private static final Pattern SOURCE_REGISTRY_TOKEN = Pattern.compile("\\bRegistries\\b");

    private enum NominalRole {
        DIMENSION("net.minecraft.world.level.Level", false),
        LEVEL_STEM("net.minecraft.world.level.dimension.LevelStem", false),
        DIMENSION_TYPE("net.minecraft.world.level.dimension.DimensionType", false),
        BIOME("net.minecraft.world.level.biome.Biome", false),
        CHUNK_GENERATOR("net.minecraft.world.level.chunk.ChunkGenerator", true),
        DENSITY_FUNCTION("net.minecraft.world.level.levelgen.DensityFunction", false),
        NOISE_SETTINGS("net.minecraft.world.level.levelgen.NoiseGeneratorSettings", false);

        final String leaf;
        final boolean codec;

        NominalRole(String leaf, boolean codec) {
            this.leaf = leaf;
            this.codec = codec;
        }

        String targetField() {
            return this == NOISE_SETTINGS ? "NOISE_GENERATOR_SETTINGS_REGISTRY" : name() + "_REGISTRY";
        }

        String fullType() {
            return RESOURCE_KEY + "<" + LEGACY_OWNER + "<" + (codec ? CODEC + "<? extends " + leaf + ">" : leaf) + ">>";
        }
    }

    private static final String ATOM = "[A-Za-z_$][A-Za-z0-9_$]*";
    private static final String ROLES = "DIMENSION|LEVEL_STEM|DIMENSION_TYPE|BIOME|CHUNK_GENERATOR";
    private static final String KEY_EXPRESSION = "((?:net\\.minecraft\\.core\\.registries\\.)?Registries\\.(" + ROLES + "))";
    private static final Pattern NOMINAL_FACTORY =
        Pattern.compile("\\b((?:net\\.minecraft\\.resources\\.)?ResourceKey\\.create)\\(\\s*" + KEY_EXPRESSION + "\\s*,");
    private static final Pattern NOMINAL_NATIVE_LOOKUP =
        Pattern.compile("\\b(" + ATOM + "(?:\\.registryAccess\\(\\))?\\.registryOrThrow)\\(\\s*" + KEY_EXPRESSION + "\\s*\\)");
    private static final String WORLDGEN_KEY_EXPRESSION =
        KEY_EXPRESSION.replace(ROLES, "DENSITY_FUNCTION|NOISE_SETTINGS");
    private static final Pattern WORLDGEN_FACTORY =
        Pattern.compile("\\b((?:net\\.minecraft\\.resources\\.)?ResourceKey\\.create)\\(\\s*" + WORLDGEN_KEY_EXPRESSION + "\\s*,");
    private record WorldgenEdit(int begin, int end, String replacement) { }
    private record NominalSite(int callAt, int fieldAt, String call, String field, NominalRole role, boolean lookup) { }

    private static List<String> expectedClasspath(Profile profile, boolean modern) {
        if (profile == Profile.PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY)
            return modern ? MODERN_CLASS_PATH : LEGACY_CLASS_PATH;
        if (profile == Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY)
            return modern ? WORLDGEN_MODERN_CLASSPATH : WORLDGEN_TARGET_CLASSPATH;
        if (!modern) return List.of(LEGACY_NAMED_JAR, NOMINAL_TARGET_DFU);
        return List.of(NOMINAL_MODERN_JAR, MODERN_CLASS_PATH.get(1), NOMINAL_MODERN_DFU,
            MODERN_CLASS_PATH.get(3), MODERN_CLASS_PATH.get(4));
    }

    /** Inputs remain proof sources, not approvals. Each graph is then checked byte-for-byte. */
    public static List<Owner> owners(Draft plan, List<Artifact> artifacts, boolean modern) {
        List<Probe> probes = modern ? plan.originalQueries : plan.targetQueries;
        if (!expectedClasspath(plan.profile, modern).equals(artifacts.stream().map(Artifact::sha256).toList()))
            throw new IllegalArgumentException("Compiler classpath does not match the explicit reviewed profile");
        var names = new LinkedHashSet<String>();
        probes.forEach(p -> names.add(p.ownerBinaryName()));
        if (plan.profile == Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY) {
            names.add(RESOURCE_KEY);
            names.add(LEGACY_OWNER);
            plan.originalQueries.stream().filter(q -> !q.method())
                .map(q -> NominalRole.valueOf(q.memberName()).leaf).forEach(names::add);
        }
        if (plan.nominal != null) {
            names.add(RESOURCE_KEY);
            names.add(LEGACY_OWNER);
            names.add(plan.nominal.leaf);
            if (plan.nominal.codec) names.add(CODEC);
        }
        return names.stream().map(s -> new Owner(s, s.equals(CODEC) ? (modern ? NOMINAL_MODERN_DFU : NOMINAL_TARGET_DFU)
            : artifacts.get(0).sha256())).toList();
    }

    private Forge1192CertifiedDimensionKey() { }

    public static final class Draft {
        private final Profile profile;
        private final NominalRole nominal;
        private final String relative;
        private final String original;
        private final String staged;
        private final List<Probe> originalQueries;
        private final List<Probe> targetQueries;

        private Draft(Profile profile, NominalRole nominal, String relative, String original, String staged, List<Probe> before, List<Probe> after) {
            this.profile = profile;
            this.nominal = nominal;
            this.relative = relative;
            this.original = original;
            this.staged = staged;
            originalQueries = List.copyOf(before);
            targetQueries = List.copyOf(after);
        }

        public String stagedSourceForCompilerOnly() { return staged; }
        public List<Probe> originalQueries() { return originalQueries; }
        public List<Probe> targetQueries() { return targetQueries; }
    }

    private static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static Probe member(String rel, String whole, int start, String text, String owner, String name,
                                boolean method, List<String> erase) {
        return method
            ? Probe.qualifiedStatic(rel,sha(whole),start,text,owner,name,erase)
            : Probe.qualifiedStaticField(rel,sha(whole),start,text,owner,name);
    }

    public static Optional<Draft> analyze(Profile profile, String relativeSource, String before) {
        if (profile == null || !relativeSource.startsWith(ROOT+"/") || !relativeSource.endsWith(".java") ||
            relativeSource.contains("..") || relativeSource.indexOf('\\')>=0) return Optional.empty();
        // The older explicit profiles also remove this import. A Unicode-escaped use
        // could rebind during the staged compilation even while the two probes pass.
        if (profile != Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY &&
            before.contains(MODERN_IMPORT) && before.contains("\\u")) return Optional.empty();
        // Java translates Unicode escapes before tokenization. A raw-token count cannot
        // see an escaped extra use of the import we may remove. Refuse such source rather
        // than let the staged javac silently bind that other reference to a different class.
        if (profile == Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY &&
            before.contains("\\u")) return Optional.empty();
        if (profile == Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY)
            return analyzeWorldgen(relativeSource,before);
        if (profile == Profile.PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY)
            return analyzeNominal(profile, relativeSource, before);
        Matcher m = ROLE.matcher(before);
        if (!m.find()) return Optional.empty();
        int originalMethod=m.start(1), originalKey=m.start(2), importAt=before.indexOf(MODERN_IMPORT);
        if (m.find() || importAt<0 || before.indexOf(MODERN_IMPORT,importAt+1)>=0 ||
            importAt>=originalMethod || (importAt>0 && before.charAt(importAt-1)!='\n') ||
            SOURCE_REGISTRY_TOKEN.matcher(before).results().count()!=2) return Optional.empty();
        if (!before.substring(0,importAt).matches("package [A-Za-z_$][A-Za-z0-9_$.]*;\\r?\\n")) return Optional.empty();
        int endImport=importAt+MODERN_IMPORT.length();
        if (endImport<before.length() && before.charAt(endImport)=='\r') endImport++;
        if (endImport>=before.length() || before.charAt(endImport)!='\n') return Optional.empty();
        endImport++;
        int removedLength=endImport-importAt;
        String staged=before.substring(0,importAt)+before.substring(endImport,originalKey)+LEGACY_KEY+
            before.substring(originalKey+MODERN_KEY.length());
        var beforeQueries=List.of(member(relativeSource,before,originalMethod,KEY_FACTORY,RESOURCE_KEY,"create",true,CREATE_ERASURE),
            member(relativeSource,before,originalKey,MODERN_KEY,MODERN_OWNER,"DIMENSION",false,List.of()));
        var afterQueries=List.of(member(relativeSource,staged,originalMethod-removedLength,KEY_FACTORY,RESOURCE_KEY,"create",true,CREATE_ERASURE),
            member(relativeSource,staged,originalKey-removedLength,LEGACY_KEY,LEGACY_OWNER,"DIMENSION_REGISTRY",false,List.of()));
        return Optional.of(new Draft(profile,null,relativeSource,before,staged,beforeQueries,afterQueries));
    }

    private static Optional<Draft> analyzeNominal(Profile profile, String file, String before) {
        var found = new java.util.ArrayList<NominalSite>();
        for (Pattern pattern : List.of(NOMINAL_FACTORY, NOMINAL_NATIVE_LOOKUP)) {
            var m = pattern.matcher(before);
            while (m.find()) {
                found.add(new NominalSite(m.start(1), m.start(2), m.group(1), m.group(2),
                    NominalRole.valueOf(m.group(3)), pattern == NOMINAL_NATIVE_LOOKUP));
                if (found.size() > 1) return Optional.empty();
            }
        }
        if (found.size() != 1) return Optional.empty();
        var site = found.get(0);
        int importAt = before.indexOf(MODERN_IMPORT);
        boolean qualified = site.field.startsWith("net.");
        int removed = 0;
        int endImport = 0;
        if (qualified) {
            if (importAt >= 0 || SOURCE_REGISTRY_TOKEN.matcher(before).results().count() != 1) return Optional.empty();
        } else {
            if (importAt < 0 || importAt >= site.callAt ||
                !before.substring(0,importAt).matches("package [A-Za-z_$][A-Za-z0-9_$.]*;\\r?\\n") ||
                SOURCE_REGISTRY_TOKEN.matcher(before).results().count() != 2) return Optional.empty();
            endImport = importAt + MODERN_IMPORT.length();
            if (endImport < before.length() && before.charAt(endImport) == '\r') endImport++;
            if (endImport >= before.length() || before.charAt(endImport) != '\n') return Optional.empty();
            removed = ++endImport - importAt;
        }
        String newFieldName = site.role.targetField(), newField = LEGACY_OWNER + "." + newFieldName;
        String prefix = qualified ? before.substring(0,site.fieldAt)
            : before.substring(0,importAt)+before.substring(endImport,site.fieldAt);
        String staged = prefix + newField + before.substring(site.fieldAt + site.field.length());
        String callName = site.lookup ? "registryOrThrow" : "create", callOwner = site.lookup ? ACCESS : RESOURCE_KEY;
        List<String> erase = site.lookup ? List.of(RESOURCE_KEY) : CREATE_ERASURE;
        List<Probe> original = List.of(
            site.lookup
                ? new Probe(file,sha(before),site.callAt,site.callAt+site.call.length(),site.call,callOwner,callName,true,false,erase)
                : member(file,before,site.callAt,site.call,callOwner,callName,true,erase),
            member(file,before,site.fieldAt,site.field,MODERN_OWNER,site.role.name(),false,List.of()));
        int callAt = site.callAt - removed;
        List<Probe> target = List.of(
            site.lookup
                ? new Probe(file,sha(staged),callAt,callAt+site.call.length(),site.call,callOwner,callName,true,false,erase)
                : member(file,staged,callAt,site.call,callOwner,callName,true,erase),
            member(file,staged,site.fieldAt-removed,newField,LEGACY_OWNER,newFieldName,false,List.of()));
        return Optional.of(new Draft(profile,site.role,file,before,staged,original,target));
    }

    private static Optional<Draft> analyzeWorldgen(String file, String before) {
        var sites = new java.util.ArrayList<NominalSite>();
        var m = WORLDGEN_FACTORY.matcher(before);
        while (m.find()) {
            sites.add(new NominalSite(m.start(1),m.start(2),m.group(1),m.group(2),
                NominalRole.valueOf(m.group(3)),false));
            if (sites.size() > 64) return Optional.empty();
        }
        if (sites.isEmpty()) return Optional.empty();
        int importAt = before.indexOf(MODERN_IMPORT);
        boolean needImport = sites.stream().anyMatch(s -> !s.field.startsWith("net."));
        if (needImport && (importAt < 0 || importAt >= sites.get(0).callAt ||
                !before.substring(0,importAt).matches("package [A-Za-z_$][A-Za-z0-9_$.]*;\\r?\\n")))
            return Optional.empty();
        if (!needImport && importAt >= 0) return Optional.empty();
        if (SOURCE_REGISTRY_TOKEN.matcher(before).results().count() != (long)sites.size()+(needImport?1:0))
            return Optional.empty();
        var edits = new java.util.ArrayList<WorldgenEdit>();
        if (needImport) {
            int end = importAt + MODERN_IMPORT.length();
            if (end < before.length() && before.charAt(end) == '\r') end++;
            if (end >= before.length() || before.charAt(end) != '\n') return Optional.empty();
            edits.add(new WorldgenEdit(importAt,end+1,""));
        }
        for (var site : sites) edits.add(new WorldgenEdit(site.fieldAt,site.fieldAt + site.field.length(),
            LEGACY_OWNER+"."+site.role.targetField()));
        var out = new StringBuilder();
        int cursor=0;
        for (var edit:edits) {
            if (edit.begin<cursor) return Optional.empty();
            out.append(before,cursor,edit.begin).append(edit.replacement);
            cursor=edit.end;
        }
        String staged=out.append(before,cursor,before.length()).toString();
        String beforeHash=sha(before), afterHash=sha(staged);
        var original = new java.util.ArrayList<Probe>();
        var target = new java.util.ArrayList<Probe>();
        for(var site:sites) {
            String targetField=LEGACY_OWNER+"."+site.role.targetField();
            original.add(Probe.qualifiedStatic(file,beforeHash,site.callAt,site.call,RESOURCE_KEY,"create",CREATE_ERASURE));
            original.add(Probe.qualifiedStaticField(file,beforeHash,site.fieldAt,site.field,MODERN_OWNER,site.role.name()));
            target.add(Probe.qualifiedStatic(file,afterHash,worldgenOffset(site.callAt,edits),site.call,RESOURCE_KEY,"create",CREATE_ERASURE));
            target.add(Probe.qualifiedStaticField(file,afterHash,worldgenOffset(site.fieldAt,edits),targetField,LEGACY_OWNER,site.role.targetField()));
        }
        return Optional.of(new Draft(Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY,null,file,before,staged,original,target));
    }

    private static int worldgenOffset(int original, List<WorldgenEdit> edits) {
        int out=original;
        for (var edit:edits)
            if (edit.end<=original) out+=edit.replacement.length()-(edit.end-edit.begin);
        return out;
    }

    private static boolean nominalProof(Draft plan, Probe q, SpanProof proof) {
        if (q.method()) return true;
        if (plan.profile == Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY) {
            return java.util.Arrays.stream(NominalRole.values())
                .filter(r -> r == NominalRole.DENSITY_FUNCTION || r == NominalRole.NOISE_SETTINGS)
                .filter(r -> q.memberName().equals(q.ownerBinaryName().equals(MODERN_OWNER)?r.name():r.targetField()))
                .anyMatch(r -> proof.fullyPinnedNominalType().filter(r.fullType()::equals).isPresent());
        }
        return plan.nominal == null || proof.fullyPinnedNominalType().filter(plan.nominal.fullType()::equals).isPresent();
    }

    public static Optional<String> releaseEdit(Draft plan, String currentOriginal, Result modern, Result legacy) {
        if (!plan.original.equals(currentOriginal) || !expectedClasspath(plan.profile,true).equals(modern.orderedClasspathArtifactSha256()) ||
            !expectedClasspath(plan.profile,false).equals(legacy.orderedClasspathArtifactSha256()) ||
            !modern.effectiveJavaRoots().equals(List.of(ROOT)) || !legacy.effectiveJavaRoots().equals(List.of(ROOT)) ||
            !sha(plan.original).equals(modern.exactJavaSourceHashes().get(plan.relative)) ||
            !sha(plan.staged).equals(legacy.exactJavaSourceHashes().get(plan.relative)) ||
            !sameProjectBeyondEdit(plan,modern,legacy) ||
            !coversExactly(plan,plan.originalQueries,modern.proven(),expectedClasspath(plan.profile,true).get(0)) ||
            !coversExactly(plan,plan.targetQueries,legacy.proven(),expectedClasspath(plan.profile,false).get(0)))
            return Optional.empty();
        return Optional.of(plan.staged);
    }

    private static boolean sameProjectBeyondEdit(Draft plan, Result modern, Result legacy) {
        var original=modern.exactJavaSourceHashes();
        var target=legacy.exactJavaSourceHashes();
        return original.keySet().equals(target.keySet()) && original.entrySet().stream()
            .allMatch(e -> e.getKey().equals(plan.relative) || e.getValue().equals(target.get(e.getKey())));
    }

    private static boolean coversExactly(Draft plan,List<Probe> requested,List<SpanProof> actual,String expectedOrigin) {
        return (plan.profile != Profile.PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY || requested.size()==actual.size()) &&
            requested.stream().allMatch(q -> actual.stream().anyMatch(p ->
            p.site().equals(q) && p.authenticatedOwnerJarSha256().equals(expectedOrigin) &&
            p.erasedReturnOrFieldType().equals(q.ownerBinaryName().equals(ACCESS) ? LEGACY_OWNER : RESOURCE_KEY) &&
            nominalProof(plan,q,p)));
    }
}
