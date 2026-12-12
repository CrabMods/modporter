package com.modporter.integration

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegacyCuriosRefmapEvidenceTest {
    @Test
    fun `recognizes the exact Curios warning and requires a verified artifact for attribution`() {
        val warning = "[17:36:28] [main/WARN] [mixin/]: Reference map 'curios.refmap.json' for curios.mixins.json " +
            "could not be read. If this is a development environment you can ignore this message"
        assertEquals("curios.mixins.json", LegacyCuriosRefmapEvidence.configName(warning))
        assertNull(LegacyCuriosRefmapEvidence.configName(warning.replace("curios.mixins.json", "other.mixins.json")))
        val applied = "[17:36:29] [main/DEBUG] [mixin/]: Mixing AccessorEntity from curios.mixins.json into net.minecraft.world.entity.Entity"
        assertTrue(LegacyCuriosRefmapEvidence.appliedConfigs(listOf(warning, applied)).isEmpty())
    }
}
