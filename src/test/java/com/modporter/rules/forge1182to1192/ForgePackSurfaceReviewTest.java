package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ForgePackSurfaceReviewTest {
    @TempDir Path project;
    private final ForgePackSurfaceReview pass = new ForgePackSurfaceReview(
        new ForgePackSurfaceReview.Formats(8, 9, 9, 10));

    @Test void applyAndAnalyzeInventoryStaticAndGeneratedWithoutWrites() throws Exception {
        String meta = "{\"pack\":{\"description\":\"authored\",\"pack_format\":3,\"_comment\":\"retained\"}}";
        file("src/main/resources/pack.mcmeta", meta);
        file("src/main/resources/assets/test/lang/en_us.json", "{}");
        file("src/generated/resources/assets/test/lang/en_us.json", "{\"changed\":\"authored\"}");
        file("src/generated/resources/data/test/loot_tables/block.json", "{}");
        var dry = pass.analyze(project);
        var applied = pass.apply(project);
        assertEquals(dry, applied);
        assertTrue(applied.getChanges().isEmpty());
        assertTrue(applied.getErrors().isEmpty());
        assertEquals(1, applied.getNotes().size());
        String message = applied.getNotes().get(0).getText();
        assertTrue(message.contains("generated: client=1, data=1, other=0"));
        assertTrue(message.contains("duplicate relative paths=1"));
        assertTrue(message.contains("Client format 8 → 9; data format 9 → 10"));
        assertEquals(meta, Files.readString(project.resolve("src/main/resources/pack.mcmeta")));
        assertEquals("{\"changed\":\"authored\"}", Files.readString(
            project.resolve("src/generated/resources/assets/test/lang/en_us.json")));
    }

    @Test void absentPackDoesNotClaimApplicableScope() {
        assertTrue(pass.analyze(project).getNotes().isEmpty());
        assertTrue(pass.apply(project).getChanges().isEmpty());
    }

    private void file(String rel, String content) throws Exception {
        Path dest = project.resolve(rel);
        Files.createDirectories(dest.getParent());
        Files.writeString(dest, content);
    }
}

