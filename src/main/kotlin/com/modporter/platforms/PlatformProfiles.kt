package com.modporter.platforms

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PlatformProfile(
    val platform: String,
    val javaRelease: Int,
    val mappingMode: String,
    val loaderVersion: String? = null,
    val gradleVersion: String? = null,
    val buildPlugin: String? = null,
    val buildPluginVersion: String? = null,
    val minecraftRange: String? = null,
    val loaderRange: String? = null,
    val dataPackFormat: Int? = null,
    val resourcePackFormat: Int? = null,
    val resourcePackMinor: Int? = null,
    val dataPackMinor: Int? = null,
    val gradleDistributionSha256: String? = null
) {
    val coordinate get() = PlatformCoordinate.parse(platform)
}

/** Configuration only. A profile's presence never grants a migration route. */
object PlatformProfiles {
    private val profiles = Json.decodeFromString<List<PlatformProfile>>(
        requireNotNull(javaClass.getResourceAsStream("/platforms/profiles.json"))
            .bufferedReader().use { it.readText() }
    ).also { entries ->
        require(entries.map { it.coordinate }.distinct().size == entries.size) { "Duplicate platform profile" }
        require(entries.all { it.javaRelease > 0 })
    }.associateBy { it.coordinate }

    val forge1201 get() = get(PlatformCoordinate("forge", "1.20.1"))
    val neo1211 get() = get(PlatformCoordinate("neoforge", "1.21.1"))
    fun get(coordinate: PlatformCoordinate) = profiles[coordinate]
        ?: error("No platform profile for $coordinate")
}
