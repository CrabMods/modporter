package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class CraftTweakerIDataReviewTest {
    @TempDir Path project;

    @Test void nativeCompoundUseAndExposedAbiAreReportedWithoutChangingSources() throws Exception {
        String evidence=System.getProperty("modporter.forge1182.craftTweakerIDataReviewEvidence");
        assumeTrue(evidence!=null,"Exact historical/target CraftTweaker SDK manifests are not configured");
        Path root=Files.createDirectories(project.resolve("src/main/java"));
        Path fixture=root.resolve("Review.java");
        String source="""
            import com.blamejared.crafttweaker.api.annotation.ZenRegister;
            import com.blamejared.crafttweaker.api.data.base.IData;
            import net.minecraft.nbt.CompoundTag;
            import org.openzen.zencode.java.ZenCodeType;

            @ZenRegister @ZenCodeType.Name("mods.fixture.DataReview")
            final class Review {
                IData escape;
                @ZenCodeType.Method public CompoundTag exposed(IData x) {
                    return (CompoundTag)x.getInternal();
                }
                @ZenCodeType.Method public CompoundTag rawEscape(IData x) {
                    escape=x;
                    return (CompoundTag)x.getInternal();
                }
                @interface Method {}
                @Method public CompoundTag foreign(IData x) {
                    return (CompoundTag)x.getInternal();
                }
            }
            """;
        Files.writeString(fixture,source);
        var report=new ForgeOriginalCraftTweakerIDataReview(evidence).apply(project);
        assertTrue(report.getErrors().isEmpty());
        assertTrue(report.getChanges().isEmpty());
        assertEquals(3,report.getRefusals().size());
        assertEquals(1,report.getRefusals().stream().filter(r->r.getReason().contains("externally callable")).count());
        assertEquals(1,report.getRefusals().stream().filter(r->r.getReason().contains("flows beyond")).count());
        assertEquals(1,report.getRefusals().stream().filter(r->r.getReason().contains("registration was not proved")).count());
        assertEquals(source,Files.readString(fixture));
        var wrong="0".repeat(64)+evidence.substring(64);
        assertEquals(1,new ForgeOriginalCraftTweakerIDataReview(wrong).apply(project).getErrors().size());
        assertEquals(source,Files.readString(fixture));
    }
}
