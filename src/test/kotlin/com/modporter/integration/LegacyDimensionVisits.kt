package com.modporter.integration

import java.nio.file.Path
import java.util.Base64

/** Stage the common native dimension probe in the existing client-only benchmark compilation unit. */
internal object LegacyDimensionVisits {
    private fun resource(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream(name)) { "Missing dimension gate resource $name" }
            .use { it.readBytes() }

    fun policy(): String = Base64.getEncoder().encodeToString(resource("/routes/strict-dimensions.json"))

    fun clientSource(harness: String): String {
        val shared = resource("/benchmark-process/ModPorterDimensionGate.java").decodeToString()
        val imports = shared.lineSequence().filter { it.startsWith("import ") && it !in harness }.joinToString("\n")
        val packageEnd = harness.indexOf(';') + 1
        require(packageEnd > 0 && "abstract class ModPorterDimensionGate" in shared)
        return harness.take(packageEnd) + "\n" + imports + harness.drop(packageEnd) + "\n" +
            shared.substring(shared.indexOf("abstract class ModPorterDimensionGate")) + "\n" + adapter
    }

    private val adapter = """
        final class LegacyDimensionGate extends ModPorterDimensionGate {
            @Override String id(Level level) { return level.dimension().location().toString(); }
            @Override int minY(ServerLevel level) { return level.getMinBuildHeight(); }
            @Override boolean spawning(ServerLevel level) {
                return level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING);
            }
            @Override void spawning(ServerLevel level, boolean enabled) {
                level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING).set(enabled, level.getServer());
            }
            @Override boolean move(ServerPlayer player, ServerLevel level, double x, double y, double z, float yaw, float pitch) {
                return player.teleportTo(level, x, y, z, Set.of(), yaw, pitch);
            }
        }
    """.trimIndent() + "\n"

    fun verifier(repo: Path): Path = repo.resolve("scripts/verify_dimension_gate.py")
}
