package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HistoricalBiomeDictionaryOwnerTest {
    @TempDir Path scratch;

    @Test void anIsolatedPrivateNestedOwnerIsRejectedBeforeJavac() throws Exception {
        rejectForeignMember("net/minecraftforge/common/BiomeDictionary$BiomeInfo.class");
    }

    @Test void aMultireleasePrivateNestedOwnerIsAlsoRejected() throws Exception {
        rejectForeignMember("META-INF/versions/17/net/minecraftforge/common/BiomeDictionary$BiomeInfo.class");
    }

    private void rejectForeignMember(String entryName) throws Exception {
        Path sources=Files.createDirectory(scratch.resolve("src"));
        Path input=sources.resolve("Stable.java");
        String java="class Stable {}";
        Files.writeString(input,java);
        Path artifact=scratch.resolve("foreign.jar");
        try(var zip=new ZipOutputStream(Files.newOutputStream(artifact))){
            zip.putNextEntry(new ZipEntry(entryName));
            zip.write(new byte[]{0,1,2,3});
            zip.closeEntry();
        }
        Path manifest=scratch.resolve("evidence.tsv");
        Files.write(manifest,List.of(TypedDictionaryProof.sha(artifact)+"\t"+artifact.toAbsolutePath()));
        var e=assertThrows(IllegalArgumentException.class,()->TypedDictionaryProof.prove(sources,manifest));
        assertTrue(e.getMessage().contains("old Forge dictionary owner shadow"));
        assertEquals(java,Files.readString(input));
    }
}

