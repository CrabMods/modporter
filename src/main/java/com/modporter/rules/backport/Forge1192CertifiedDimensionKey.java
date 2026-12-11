package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.SpanProof;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One conservative end-to-end semantic profile, intentionally unregistered.
 * A draft is never permission to write. Modern and legacy compiler proofs for
 * the exact proposed field/method spans are both required to obtain the edit.
 */
public final class Forge1192CertifiedDimensionKey {
    private static final String MODERN_FIXTURE_JAR = "7b1b0a438bd92e606e9507dbf20f22b6bf68864d0ce557de7685ef7c2033a4a4";
    private static final String LEGACY_NAMED_JAR = "7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53";
    public enum Profile { PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY }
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

    private Forge1192CertifiedDimensionKey() { }

    public static final class Draft {
        private final String relative;
        private final String original;
        private final String staged;
        private final List<Probe> originalQueries;
        private final List<Probe> targetQueries;

        private Draft(String relative, String original, String staged, List<Probe> before, List<Probe> after) {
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
        return new Probe(rel,sha(whole),start,start+text.length(),text,owner,name,method,true,erase);
    }

    public static Optional<Draft> analyze(Profile profile, String relativeSource, String before) {
        if (profile != Profile.PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY || !relativeSource.startsWith(ROOT+"/") || !relativeSource.endsWith(".java") ||
            relativeSource.contains("..") || relativeSource.indexOf('\\')>=0) return Optional.empty();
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
        return Optional.of(new Draft(relativeSource,before,staged,beforeQueries,afterQueries));
    }

    public static Optional<String> releaseEdit(Draft plan, String currentOriginal, Result modern, Result legacy) {
        if (!plan.original.equals(currentOriginal) || !MODERN_CLASS_PATH.equals(modern.orderedClasspathArtifactSha256()) ||
            !LEGACY_CLASS_PATH.equals(legacy.orderedClasspathArtifactSha256()) ||
            !modern.effectiveJavaRoots().equals(List.of(ROOT)) || !legacy.effectiveJavaRoots().equals(List.of(ROOT)) ||
            !sha(plan.original).equals(modern.exactJavaSourceHashes().get(plan.relative)) ||
            !sha(plan.staged).equals(legacy.exactJavaSourceHashes().get(plan.relative)) ||
            !sameProjectBeyondEdit(plan,modern,legacy) ||
            !coversExactly(plan.originalQueries,modern.proven(),MODERN_FIXTURE_JAR) || !coversExactly(plan.targetQueries,legacy.proven(),LEGACY_NAMED_JAR))
            return Optional.empty();
        return Optional.of(plan.staged);
    }

    private static boolean sameProjectBeyondEdit(Draft plan, Result modern, Result legacy) {
        var original=modern.exactJavaSourceHashes();
        var target=legacy.exactJavaSourceHashes();
        return original.keySet().equals(target.keySet()) && original.entrySet().stream()
            .allMatch(e -> e.getKey().equals(plan.relative) || e.getValue().equals(target.get(e.getKey())));
    }

    private static boolean coversExactly(List<Probe> requested,List<SpanProof> actual,String expectedOrigin) {
        return requested.stream().allMatch(q -> actual.stream().anyMatch(p ->
            p.site().equals(q) && p.authenticatedOwnerJarSha256().equals(expectedOrigin) && p.erasedReturnOrFieldType().equals(RESOURCE_KEY)));
    }
}
