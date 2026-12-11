package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

final class ForgeOriginalClientColorReviewTest {
    @TempDir Path temp;

    @Test void invalidEvidenceCannotWriteOrStopUnrelatedPasses() throws Exception {
        var project=Files.createDirectory(temp.resolve("project"));
        var source=Files.createDirectories(project.resolve("src/main/java")).resolve("Sample.java");
        var original="final class Sample {}\n";
        Files.writeString(source,original,StandardCharsets.UTF_8);
        var pass=new ForgeOriginalClientColorReview("not a manifest");
        assertFalse(pass.getAbortOnErrors());
        assertTrue(pass.getRegisteredRuleIds().contains("forge-client-color-custody-review"));
        for(var report:java.util.List.of(pass.analyze(project),pass.apply(project))){
            assertEquals(1,report.getErrors().size());
            assertTrue(report.getErrors().get(0).contains("Invalid explicit historical client color review evidence"));
            assertTrue(report.getChanges().isEmpty());
            assertTrue(report.getRefusals().isEmpty());
            assertEquals(original,Files.readString(source,StandardCharsets.UTF_8));
        }
    }

    @Test void digestAndRolesAreIndependentFailClosedChecks() throws Exception {
        var manifest=Files.createFile(temp.resolve("color.tsv")).toRealPath();
        var hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[0]));
        assertTrue(assertThrows(IllegalArgumentException.class,
            ()->new TypedClientColorReviewProfile(manifest,"0".repeat(64)).admit())
            .getMessage().contains("digest mismatch"));
        assertTrue(assertThrows(IllegalArgumentException.class,
            ()->new TypedClientColorReviewProfile(manifest,hash).admit())
            .getMessage().contains("Missing historical client color compile role"));
    }
}
