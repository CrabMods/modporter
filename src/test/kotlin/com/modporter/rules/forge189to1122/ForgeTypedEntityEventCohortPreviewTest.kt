package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedEntityEventCohortPreviewTest {
    @TempDir lateinit var tmp: Path
    @Test fun observesOnlyExistingEntitySlotsAndNeverWrites() {
        val path = System.getenv("MODPORTER_FORGE189_ENTITY_PREVIEW_INPUTS")
        assumeTrue(!path.isNullOrBlank())
        val pass = ForgeTypedPartialMathCohortPass(Path.of(requireNotNull(path)),eventPreview=true)
        val dir = Files.createDirectories(tmp.resolve("project/src/main/java"))
        val file=dir.resolve("Listener.java")
        val src="""
           import net.minecraftforge.event.entity.EntityJoinWorldEvent;
           import net.minecraftforge.event.entity.living.LivingEvent;
           class Listener {
             Object a(EntityJoinWorldEvent event) { return event.entity; }
             Object excluded(EntityJoinWorldEvent event) { return event.world; }
             Object b(LivingEvent event) { return event.entityLiving; }
             float unrelated(float x) { return net.minecraft.util.MathHelper.sin(x); }
             Object c(Unrelated source) { return source.entity; }
             static class Unrelated { public final Object entity = new Object(); }
           }
        """.trimIndent()
        Files.writeString(file,src)
        val analyze=pass.analyze(tmp.resolve("project"))
        assertTrue(analyze.changes.isEmpty())
        assertEquals(2,analyze.refusals.size)
        assertTrue(analyze.refusals.all { "no exact" in it.reason })
        assertEquals(src,Files.readString(file))
        val rejected=pass.apply(tmp.resolve("project"))
        assertTrue(rejected.errors.single().contains("Analyze-only"))
        assertTrue(rejected.changes.isEmpty())
        assertEquals(src,Files.readString(file))
    }
}
