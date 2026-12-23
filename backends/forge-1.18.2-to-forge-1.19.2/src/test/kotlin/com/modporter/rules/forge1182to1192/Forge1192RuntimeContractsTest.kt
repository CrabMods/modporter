package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192RuntimeContractsTest {
    @TempDir lateinit var temp: Path

    @Test fun `accepts valid 1_19_2 build_gradle, mods_toml, and pack_mcmeta`() {
        val modDir = temp.resolve("validmod").createDirectories()
        modDir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
            """.trimIndent()
        )
        val res = modDir.resolve("src/main/resources").createDirectories()
        res.resolve("META-INF").createDirectories().resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            [[mods]]
            modId="validmod"
            version="1.0.0"
            """.trimIndent()
        )
        res.resolve("pack.mcmeta").writeText("""{"pack": {"description": "valid", "pack_format": 9, "forge:data_pack_format": 10}}""")

        val result = Forge1192RuntimeContracts(Forge1182SdkContext()).apply(modDir)
        assertEquals(0, result.errorCount, result.errors.joinToString())
        assertTrue(Forge1192RuntimeContracts.RULE_GRADLE_TARGET in result.acceptedMatches)
        assertTrue(Forge1192RuntimeContracts.RULE_MODS_TOML_CONTRACT in result.acceptedMatches)
        assertTrue(Forge1192RuntimeContracts.RULE_PACK_FORMAT_CONTRACT in result.acceptedMatches)
    }

    @Test fun `rejects stale 1_18_2 loaderVersion and pack_format`() {
        val modDir = temp.resolve("stalemod").createDirectories()
        modDir.resolve("build.gradle").writeText("dependencies { minecraft 'net.minecraftforge:forge:1.18.2-40.3.0' }\n")
        val res = modDir.resolve("src/main/resources").createDirectories()
        res.resolve("META-INF").createDirectories().resolve("mods.toml").writeText("modLoader=\"javafml\"\nloaderVersion=\"[40,)\"\n")
        res.resolve("pack.mcmeta").writeText("""{"pack": {"description": "stale", "pack_format": 8}}""")

        val result = Forge1192RuntimeContracts(Forge1182SdkContext()).apply(modDir)
        assertEquals(3, result.errorCount)
        assertTrue(Files.exists(res.resolve("pack.mcmeta")))
    }
}
