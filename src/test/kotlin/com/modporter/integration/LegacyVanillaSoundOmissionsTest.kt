package com.modporter.integration

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class LegacyVanillaSoundOmissionsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `matches only the two vanilla omissions from the exact sound engine warning`() {
        val prefix = "[15:36:53] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: "
        assertEquals("item.goat_horn.play", LegacyVanillaSoundOmissions.soundName(prefix + "minecraft:item.goat_horn.play"))
        assertNull(LegacyVanillaSoundOmissions.soundName(prefix + "minecraft:item.goat_horn.sound.0"))
        assertNull(LegacyVanillaSoundOmissions.soundName(prefix + "example:item.goat_horn.play"))
        assertNull(LegacyVanillaSoundOmissions.soundName(prefix.replace("/WARN", "/ERROR") + "minecraft:item.goat_horn.play"))
    }

    @Test
    fun `a matching launcher needs the pinned Mojang asset bytes`() {
        val indexes = Files.createDirectory(temp.resolve("indexes"))
        Files.writeString(indexes.resolve("17.json"), "{}")
        val args = "[15:36:40] [main/INFO] [cp.mo.mo.Launcher/MODLAUNCHER]: ModLauncher running: args " +
            "[--launchTarget, forgeclientdev, --assetIndex, 17, --assetsDir, $temp, --fml.mcVersion, 1.21.1, --fml.neoForgeVersion, 21.1.230]"
        assertFalse(LegacyVanillaSoundOmissions.verified(listOf(args)))
    }
}
