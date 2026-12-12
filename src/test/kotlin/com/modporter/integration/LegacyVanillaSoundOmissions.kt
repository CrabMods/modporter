package com.modporter.integration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path

internal object LegacyVanillaSoundOmissions {
    private val missingEvent = Regex(
        """^\[[^\]]+] \[Render thread/WARN] \[minecraft/SoundEngine]: Missing sound for event: minecraft:([a-z0-9_.]+)$"""
    )
    private val emptyEvent = Regex(
        """^\[[^\]]+] \[Render thread/WARN] \[minecraft/SoundEngine]: Unable to play empty soundEvent: minecraft:([a-z0-9_./-]+)$"""
    )
    private val vanillaOmissions = setOf("item.goat_horn.play", "entity.goat.screaming.horn_break")
    private val assetsArgument = Regex("""(?:^|, )--assetsDir, ([^,\]]+)(?:, |$)""")
    private const val mojangSoundObject = "09eab141cce7550f9a74c65db0e9abbb342cf50f"
    private const val indexSha = "e46f30200ee59d5b637ddd5d022cc01ac2c637652d5d08f5cbf251b42c287ed2"
    private const val soundsSha = "51b23584d267ba37d3a1bafd4f24d3dda07672ab91672ea6f7a1bc86067a1a6b"

    fun soundName(line: String): String? =
        missingEvent.matchEntire(line)?.groupValues?.get(1)?.takeIf { it in vanillaOmissions }
            ?: emptyEvent.matchEntire(line)?.groupValues?.get(1)

    fun matchesKind(line: String, sound: String): Boolean =
        if (sound in vanillaOmissions) missingEvent.matches(line) else emptyEvent.matches(line)

    /** The 1.21.1 SoundEngine checks every registered event, including these omissions in Mojang's asset index. */
    fun verified(lines: List<String>): Boolean = verifiedEvents(lines).containsAll(vanillaOmissions)

    fun verifiedEvents(lines: List<String>): Set<String> {
        val arguments = lines.firstOrNull { it.contains("/MODLAUNCHER]: ModLauncher running: args [") }
            ?.substringAfter("ModLauncher running: args [")?.removeSuffix("]") ?: return emptySet()
        val tokens = arguments.split(", ").zipWithNext().toMap()
        if (tokens["--launchTarget"] != "forgeclientdev" || tokens["--fml.mcVersion"] != "1.21.1" ||
            tokens["--fml.neoForgeVersion"] != "21.1.230" || tokens["--assetIndex"] != "17") return emptySet()
        val recordedRoot = assetsArgument.find(arguments)?.groupValues?.get(1) ?: return emptySet()
        return runCatching {
            val root = Path.of(recordedRoot)
            if (!root.isAbsolute) return emptySet()
            val index = root.resolve("indexes/17.json")
            val sounds = root.resolve("objects/09/$mojangSoundObject")
            if (Files.size(index) != 449757L || LegacyBenchmarkReceiptCache.hash(index) != indexSha ||
                Files.size(sounds) != 514016L || LegacyBenchmarkReceiptCache.hash(sounds) != soundsSha) return emptySet()
            val definitions = Json.parseToJsonElement(Files.readString(sounds)).jsonObject
            if (vanillaOmissions.any { it in definitions }) return emptySet()
            val empty = definitions.filterValues { (it.jsonObject["sounds"] as? JsonArray)?.isEmpty() == true }.keys
            vanillaOmissions + empty
        }.getOrDefault(emptySet())
    }
}
