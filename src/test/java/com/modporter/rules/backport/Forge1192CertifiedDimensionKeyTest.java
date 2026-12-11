package com.modporter.rules.backport;

import static com.modporter.rules.backport.Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY;
import static com.modporter.rules.backport.Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

final class Forge1192CertifiedDimensionKeyTest {
    private static final String PATH = "src/main/java/probe/KeyOwner.java";
    private static final String INPUT = """
        package probe;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceKey;
        class KeyOwner { Object key(Object id) { return ResourceKey.create(Registries.DIMENSION, id); } }
        """;

    @Test void exactCandidateIsOnlyStagingUntilDualCompilerApproval() {
        var draft=Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,PATH,INPUT)
            .orElseThrow();
        assertEquals(INPUT.replace("import net.minecraft.core.registries.Registries;\n","")
            .replace("Registries.DIMENSION","net.minecraft.core.Registry.DIMENSION_REGISTRY"),draft.stagedSourceForCompilerOnly());
        assertEquals(2,draft.originalQueries().size());
        assertEquals(2,draft.targetQueries().size());
    }

    @Test void defaultCustomRootsAndOtherRolesHaveNoCandidate() {
        assertFalse(Forge1192CertifiedDimensionKey.analyze(null,PATH,INPUT).isPresent());
        assertFalse(Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,
            "generated/src/probe/KeyOwner.java",INPUT).isPresent());
        assertFalse(Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,PATH,
            INPUT.replace("Registries.DIMENSION","Registries.LEVEL_STEM")).isPresent());
        assertFalse(Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,PATH,
            INPUT.replace("import net.minecraft.core.registries.Registries;",
                "/*\nimport net.minecraft.core.registries.Registries;\n*/")).isPresent());
    }
    @Test void explicitNominalProfileKeepsNativeReceiverAndRoleDistinct() {
        String source = """
            package probe;
            import net.minecraft.core.registries.Registries;
            class KeyOwner { Object read(Object access) { return access.registryOrThrow(Registries.LEVEL_STEM); } }
            """;
        assertFalse(Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,PATH,source).isPresent());
        var d=Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY,PATH,source)
            .orElseThrow();
        assertEquals("access.registryOrThrow",d.originalQueries().get(0).exactText());
        assertEquals(d.originalQueries().get(0).ownerBinaryName(),d.targetQueries().get(0).ownerBinaryName());
        assertEquals(false,d.targetQueries().get(0).requireStatic());
        assertEquals("LEVEL_STEM_REGISTRY",d.targetQueries().get(1).memberName());
    }

    @Test void explicitQualifiedFormDoesNotRequireOrDeleteAnImport() {
        String source = """
            package probe;
            class KeyOwner { Object key(Object id) {
                return net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, id);
            } }
            """;
        var d=Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY,PATH,source)
            .orElseThrow();
        assertEquals(source.replace("net.minecraft.core.registries.Registries.DIMENSION",
            "net.minecraft.core.Registry.DIMENSION_REGISTRY"),d.stagedSourceForCompilerOnly());
        assertFalse(Forge1192CertifiedDimensionKey.analyze(PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY,PATH,
            source.replace("Registries.DIMENSION","Registries.BLOCK_ENTITY_TYPE")).isPresent());
    }
}
