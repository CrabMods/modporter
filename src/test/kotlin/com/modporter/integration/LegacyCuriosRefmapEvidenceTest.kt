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
        assertEquals("curios.mixins.json", LegacyUpstreamRefmapEvidence.configName(warning))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("curios.mixins.json", "other.mixins.json")))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("curios.mixins.json", "crafttweaker.mixins.json")))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("curios", "aether")))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("WARN", "ERROR")))
        assertEquals("crafttweaker.mixins.json", LegacyUpstreamRefmapEvidence.configName(warning.replace("curios", "crafttweaker")))
        val applied = "[17:36:29] [main/DEBUG] [mixin/]: Mixing AccessorEntity from curios.mixins.json into net.minecraft.world.entity.Entity"
        val launch = "[17:36:20] [main/INFO] [cp.mo.mo.Launcher/MODLAUNCHER]: ModLauncher running: args [--launchTarget, forgeserverdev, --gameDir, .]"
        assertTrue(LegacyUpstreamRefmapEvidence.verifiedConfigs(listOf(launch, warning, applied), emptyList()).isEmpty())
        val zero = warning.replace("curios", "nitrogen_internals")
        val prepare = "[17:36:28] [main/DEBUG] [mixin/]: Preparing nitrogen_internals.mixins.json (0)"
        assertTrue(LegacyUpstreamRefmapEvidence.verifiedConfigs(listOf(launch, zero, prepare), emptyList()).isEmpty())
    }
}
