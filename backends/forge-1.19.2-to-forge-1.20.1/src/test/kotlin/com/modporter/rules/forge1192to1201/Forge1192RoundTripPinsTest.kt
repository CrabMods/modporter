package com.modporter.rules.forge1192to1201

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192RoundTripPinsTest {
    @Test fun `forward gradle properties retargets verified JEI, Botania, and mcp_mappings only when consumer exists`() {
        val pass = Forge1192ToForge1201GradleBuildPass(Forge1192SdkContext())
        val props = """
            mcversion=1.19.2
            mcp_mappings=1.19.2
            jei_version=11.81.0.1103
            botania=1.19.2-440.2-FORGE
        """.trimIndent()

        val withConsumers = pass.rewriteProperties(
            props,
            """dependencies { compileOnly fg.deobf("mezz.jei:jei-1.19.2-forge-api:${'$'}{jei_version}")
                compileOnly fg.deobf("vazkii.botania:Botania:${'$'}{botania}") }""",
        )
        assertTrue("mcversion=1.20.1" in withConsumers)
        assertTrue("mcp_mappings=1.20.1" in withConsumers)
        assertTrue("jei_version=15.2.0.22" in withConsumers)
        assertTrue("botania=1.20.1-441-FORGE-SNAPSHOT" in withConsumers)

        val withoutConsumers = pass.rewriteProperties(props, "dependencies {}")
        assertTrue("jei_version=11.81.0.1103" in withoutConsumers)
        assertTrue("botania=1.19.2-440.2-FORGE" in withoutConsumers)
        assertEquals(withoutConsumers.contains("mcp_mappings=1.20.1"), true)
    }
}
