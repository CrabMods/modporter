package com.modporter.rules.neoforge1211to2612

import org.junit.jupiter.api.Test
import kotlin.test.*

class Neo2612PublicInventoryTest {
    private fun old()=requireNotNull(javaClass.getResourceAsStream("/fixtures/public-runtime-inventory-v1.ps1")).bufferedReader().use { it.readText() }.replace("\r\n","\n")
    @Test fun `the reviewed inventory upgrades to native directory inspection and replay is unchanged`() {
        val source=old();val target=Neo2612PublicRuntime.migrateInventory(source)
        assertNotEquals(source,target)
        assertTrue(target.contains("Get-ModporterProcessCurrentDirectory"))
        assertTrue(target.contains("modporter.nativeProcessDirectory="))
        assertTrue(target.contains("ProcessLaunchReaderV1"))
        assertTrue(target.contains("-CommandLine \$commandLine -ProcessId \$processId"))
        assertEquals(target,Neo2612PublicRuntime.migrateInventory(target))
        assertEquals(target.replace("\n","\r\n"),Neo2612PublicRuntime.migrateInventory(source.replace("\n","\r\n")))
    }
    @Test fun `a user edited inventory remains byte equal`() {
        val source=old()+"\n# source project customization\n"
        assertEquals(source,Neo2612PublicRuntime.migrateInventory(source))
    }
}
