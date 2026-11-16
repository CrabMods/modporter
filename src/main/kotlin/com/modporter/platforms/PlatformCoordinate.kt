package com.modporter.platforms

/** Minecraft identifiers are opaque release IDs, never decimal numbers or SemVer ranges. */
data class PlatformCoordinate(val loader: String, val minecraft: String) {
    init {
        require(loader in setOf("forge", "neoforge", "fabric")) { "Unknown loader: $loader" }
        require(minecraft.matches(Regex("[0-9][A-Za-z0-9.+_-]*"))) { "Invalid Minecraft version: $minecraft" }
    }

    override fun toString() = "$loader@$minecraft"

    companion object {
        fun parse(value: String): PlatformCoordinate {
            val parts = value.split('@')
            require(parts.size == 2) { "Expected loader@minecraft-version, got '$value'" }
            return PlatformCoordinate(parts[0], parts[1])
        }
    }
}
