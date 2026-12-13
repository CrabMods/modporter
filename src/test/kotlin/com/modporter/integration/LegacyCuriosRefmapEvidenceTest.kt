package com.modporter.integration

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegacyCuriosRefmapEvidenceTest {
    @Test
    fun `menu evidence needs complete server proof and all non deferred client mixins`() {
        val proof = LegacyUpstreamRefmapEvidence
        val entry = LegacyUpstreamRefmapEvidence.Config("sample", setOf("Entity", "World", "Client", "Packet"),
            4, false, setOf("Entity", "World"))
        val observed = listOf("Client", "Entity")
        val deferred = setOf("World", "Packet")
        assertTrue(proof.titleApplications(entry, observed, deferred, true))
        assertFalse(proof.titleApplications(entry, observed, deferred, false))
        assertFalse(proof.titleApplications(entry, observed, setOf("Packet"), true))
        assertFalse(proof.titleApplications(entry, observed + "Other", deferred, true))
        assertFalse(proof.titleApplications(entry, listOf("Entity"), deferred, true))
        assertFalse(proof.titleApplications(entry, listOf("Client"), deferred, true))
    }

    @Test
    fun `all common applications require exact declared classes on the running side`() {
        val proof = LegacyUpstreamRefmapEvidence
        val group = LegacyUpstreamRefmapEvidence.Config("example.mixin", setOf("First", "Second", "Client"),
            3, false, setOf("First", "Second"))
        assertTrue(proof.allCommonApplied(group, listOf("First", "Second")))
        assertTrue(proof.allCommonApplied(group, listOf("Client", "First", "Second")))
        assertFalse(proof.allCommonApplied(group, listOf("Client", "First")))
        assertFalse(proof.allCommonApplied(group, listOf("First", "Second", "Other")))
        assertFalse(proof.allCommonApplied(group.copy(hasPlugin = true), listOf("First", "Second")))
    }

    @Test
    fun `duplicate declarations require every active class in the same verified package`() {
        val proof = LegacyUpstreamRefmapEvidence
        val group = LegacyUpstreamRefmapEvidence.Config("example.mixin", setOf("ui.First", "ui.Second"), 2, false)
        val observed = mapOf("shared" to listOf("ui.First", "ui.Second"))
        fun accepted(shared: LegacyUpstreamRefmapEvidence.Config, logs: Map<String, List<String>> = observed) =
            proof.duplicateApplications("loader", mapOf("loader" to group, "shared" to shared), logs)
        assertTrue(accepted(group))
        assertFalse(accepted(group, mapOf("shared" to listOf("ui.First"))))
        assertFalse(accepted(group.copy(packageName = "elsewhere")))
        assertFalse(accepted(group.copy(hasPlugin = true)))
        assertFalse(accepted(group.copy(active = setOf("ui.First"))))
        assertFalse(accepted(group, mapOf("unverified" to observed.getValue("shared"))))
    }

    @Test
    fun `recognizes the exact Curios warning and requires a verified artifact for attribution`() {
        val warning = "[17:36:28] [main/WARN] [mixin/]: Reference map 'curios.refmap.json' for curios.mixins.json " +
            "could not be read. If this is a development environment you can ignore this message"
        assertEquals("curios.mixins.json", LegacyUpstreamRefmapEvidence.configName(warning))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("curios.mixins.json", "other.mixins.json")))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("curios.mixins.json", "crafttweaker.mixins.json")))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("curios", "aether")))
        assertNull(LegacyUpstreamRefmapEvidence.configName(warning.replace("curios", "create")))
        assertEquals("ponder-common.mixins.json", LegacyUpstreamRefmapEvidence.configName(
            warning.replace("curios.mixins", "ponder-common.mixins").replace("curios.refmap", "ponder.refmap")))
        assertEquals("journeymap.mixins.json", LegacyUpstreamRefmapEvidence.configName(
            warning.replace("curios.refmap", "journeymap-refmap").replace("curios.mixins", "journeymap.mixins")))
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
