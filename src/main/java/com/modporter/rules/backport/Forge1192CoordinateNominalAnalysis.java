package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Owner;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Result;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Composes the exact LEVEL_STEM and coordinate capabilities for analysis, never for emission. */
public final class Forge1192CoordinateNominalAnalysis {
    private Forge1192CoordinateNominalAnalysis() { }

    private static final String ROOT = "src/main/java";
    private static final String BLOCK = "net.minecraft.core.BlockPos";
    private static final String RESOURCE = "net.minecraft.resources.ResourceKey";
    private static final String ACCESS = "net.minecraft.core.RegistryAccess";
    private static final String REGISTRY = "net.minecraft.core.Registry";
    private static final String REGISTRIES = "net.minecraft.core.registries.Registries";
    private static final String LEVEL_STEM = "net.minecraft.world.level.dimension.LevelStem";
    private static final String FIELD_TYPE = RESOURCE+"<"+REGISTRY+"<"+LEVEL_STEM+">>";
    private static final String ANNOTATIONS = "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7";
    private static final List<String> FROM = List.of(
        "72b7831c02dcb4b13beb4efdf7c91b2a086394d23291a3b4b6f1ec525a8e1345",
        "9578bf2a1700cf20d21746a2ee89e57ba1abbd37fa9feda68ff5e9a28473a7f9",
        "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef",
        "a42edc9cab792e39fe39bb94f3fca655ed157ff87a8af78e1d6ba5b07c4a00ab",
        "0cdd163ce3598a20fc04eee71b140b24f6f2a3b35f0a499dbbdd9852e83fbfaf",
        ANNOTATIONS);
    private static final List<String> TO = List.of(
        "7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53",
        "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d",
        ANNOTATIONS);

    public static Result prove(Path root, List<Artifact> artifacts, List<Probe> coordinates, List<Probe> key,
                               boolean original) throws java.io.IOException {
        var expected = original ? FROM : TO;
        if (!artifacts.stream().map(Artifact::sha256).toList().equals(expected))
            throw new IllegalArgumentException("Compiler classpath is not the exact composed profile");
        if (coordinates.isEmpty() || key.size()!=2 || key.get(0).relativeSource().equals(coordinates.get(0).relativeSource()) ||
            !key.get(1).memberName().equals(original ? "LEVEL_STEM" : "LEVEL_STEM_REGISTRY"))
            throw new IllegalArgumentException("Expected separated coordinate and LEVEL_STEM Java plan");
        var names = new ArrayList<>(List.of(BLOCK, RESOURCE, REGISTRY, LEVEL_STEM));
        if (original) names.add(REGISTRIES);
        if (key.get(0).ownerBinaryName().equals(ACCESS)) names.add(ACCESS);
        var joined = new ArrayList<>(coordinates);
        joined.addAll(key);
        var result = VerifiedJavaNativeSpans.prove(root, List.of(root.resolve(ROOT)), artifacts,
            names.stream().map(n -> new Owner(n, expected.get(0))).toList(), joined);
        if (!result.effectiveJavaRoots().equals(List.of(ROOT)) || !result.orderedClasspathArtifactSha256().equals(expected)
            || result.proven().size() != joined.size())
            throw new IllegalArgumentException("Incomplete compiled original/target composition");
        for (var p : joined) {
            var established = result.proven().stream().filter(s->s.site().equals(p) &&
                s.authenticatedOwnerJarSha256().equals(expected.get(0))).findFirst().orElseThrow(
                    ()->new IllegalArgumentException("Missing exact native composition span"));
            String returnType = p.ownerBinaryName().equals(BLOCK) ? BLOCK :
                p.ownerBinaryName().equals(ACCESS) ? REGISTRY : RESOURCE;
            if (!established.erasedReturnOrFieldType().equals(returnType) ||
                (p.equals(key.get(1)) && established.fullyPinnedNominalType().filter(FIELD_TYPE::equals).isEmpty()))
                throw new IllegalArgumentException("The native leaf/constructor certificate differs");
        }
        return result;
    }
}

