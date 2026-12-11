package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypedFluidVolumeTest {
    @TempDir Path root;

    @Test void admitsNativeConstantOnlyThroughExactTypeOrExplicitStaticImport() throws Exception {
        var cp=old();
        var accepted=review(cp,"""
            import net.minecraftforge.fluids.FluidAttributes;
            import static net.minecraftforge.fluids.FluidAttributes.BUCKET_VOLUME;
            @Capacity(FluidAttributes.BUCKET_VOLUME)
            final class Fixture { int n=BUCKET_VOLUME; }
            @interface Capacity { int value(); }
            """);
        assertEquals(2,accepted.sites().size());
        assertEquals(3,accepted.edits().size());
        assertTrue(accepted.holds().isEmpty());
        var noUse=review(cp,"import net.minecraftforge.fluids.FluidAttributes; final class Fixture {}");
        assertEquals(0,noUse.sites().size());
        assertTrue(noUse.holds().stream().anyMatch(h->h.reason().contains("No native bucket constant use")));
    }

    @Test void refusesEvaluatedQualifierAndUnrelatedLegacyApiWithoutMistakingSameFqnAuthor() throws Exception {
        var cp=old();
        var held=review(cp,"""
            import net.minecraftforge.fluids.FluidAttributes;
            final class Fixture {
                FluidAttributes.Builder builder;
                FluidAttributes receiver(){return null;}
                int n=receiver().BUCKET_VOLUME;
            }
            """);
        assertTrue(held.holds().stream().anyMatch(h->h.reason().contains("valued qualifier may execute")));
        assertTrue(held.holds().stream().anyMatch(h->h.reason().contains("outside the exact bucket")));
        var author=review(cp,"""
            package net.minecraftforge.fluids;
            class FluidAttributes { static final int BUCKET_VOLUME=71; }
            final class Fixture { int n=FluidAttributes.BUCKET_VOLUME; }
            """);
        assertTrue(author.edits().isEmpty()&&author.sites().isEmpty()&&author.holds().isEmpty());
    }

    private List<Path> old() throws Exception {
        var configured=System.getProperty("modporter.test.forge1192.fluidVolumeLegacySdk");
        assumeTrue(configured!=null,"optional exact Forge 40.2 bucket volume compiler manifest");
        var manifest=Path.of(configured).toRealPath();
        var sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(manifest)));
        return HistoricRegistryAndTickClasspath.admitFluidVolume(manifest,sha,true);
    }

    private TypedFluidVolumeReview.Plan review(List<Path> cp,String text) throws Exception {
        var src=Files.createTempDirectory(root,"typed");
        Files.writeString(src.resolve("Fixture.java"),text);
        return HistoricJavaAttribution.compile(src,cp,HistoricJavaAttribution.freezeAnchored(src),true,
            "Original native bucket fixture did not attribute",
            units->TypedFluidVolumeReview.inspect(units,false));
    }
}
