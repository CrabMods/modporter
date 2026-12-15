package com.modporter.integration

import java.nio.file.Path
import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Stage the common native dimension probe in the existing client-only benchmark compilation unit. */
internal object LegacyDimensionVisits {
    private fun resource(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream(name)) { "Missing dimension gate resource $name" }
            .use { it.readBytes() }

    fun policy(): String = Base64.getEncoder().encodeToString(resource("/routes/strict-dimensions.json"))

    fun clientSource(harness: String): String {
        val sources = listOf("ModPorterDimensionGate", "ModPorterContentGate").map { name ->
            resource("/benchmark-process/$name.java").decodeToString()
        }
        val imports = sources.flatMap { it.lines() }.filter { it.startsWith("import ") && it !in harness }
            .distinct().joinToString("\n")
        val packageEnd = harness.indexOf(';') + 1
        require(packageEnd > 0)
        val gates = sources.joinToString("\n") { it.substring(it.indexOf("abstract class ModPorter")) }
        return harness.take(packageEnd) + "\n" + imports + harness.drop(packageEnd) + "\n" + gates + "\n" + adapter +
            "\n" + resource("/benchmark-process/LegacyMuseumGate.java.template").decodeToString()
    }

    private val adapter = """
        final class LegacyContentGate extends ModPorterContentGate {
            LegacyContentGate(String namespace) { super(namespace); }

            @Override void resetCooldown(ServerPlayer player, ItemStack stack) {
                if (player.getCooldowns().isOnCooldown(stack.getItem())) player.getCooldowns().removeCooldown(stack.getItem());
            }

            @Override Entity spawn(EntityType<?> type, ServerLevel level, BlockPos pos) {
                return type.spawn(level, pos, net.minecraft.world.entity.MobSpawnType.COMMAND);
            }
        }

        final class LegacyDimensionGate extends ModPorterDimensionGate {
            @Override String id(Level level) { return level.dimension().location().toString(); }
            @Override int minY(ServerLevel level) { return level.getMinBuildHeight(); }
            @Override void surfaceTicket(ServerLevel level, ChunkPos chunk, boolean add) {
                var type = net.minecraft.server.level.TicketType.PORTAL;
                BlockPos key = chunk.getMiddleBlockPosition(64);
                if (add) level.getChunkSource().addRegionTicket(type, chunk, 2, key);
                else level.getChunkSource().removeRegionTicket(type, chunk, 2, key);
            }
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

    /** Read each byte once. An incomplete record is retried after the native logger flushes it. */
    class Progress {
        private var offset = 0L
        private val seen = mutableSetOf<String>()

        fun additionalSeconds(log: Path): Long {
            val count = seen.size
            java.io.RandomAccessFile(log.toFile(), "r").use { file ->
                file.seek(offset)
                val limit = file.length()
                while (file.filePointer < limit) {
                    val line = file.readLine() ?: break
                    val next = file.filePointer
                    if (next >= limit) {
                        file.seek(next - 1)
                        if (file.read() != 10) break
                    }
                    offset = next
                    for (marker in listOf("[ModPorterContent] OK ", "[ModPorterDimensions] SERVER ")) {
                        if (marker in line) seen.add(marker + line.substringAfter(marker).substringBefore(' '))
                    }
                }
            }
            return 5L * (seen.size - count)
        }
    }

    fun origins(log: Path): Path = log.resolveSibling(log.fileName.toString() + ".origins.json")

    fun recordOrigins(log: Path, evidence: Map<Int, String>) {
        val lines = evidence.mapKeys { it.key.toString() } + mapOf(
            "policy" to "verified-upstream-and-vanilla.v2", "sha256" to LegacyBenchmarkReceiptCache.hash(log)
        )
        java.nio.file.Files.writeString(origins(log), Json.encodeToString(lines), java.nio.file.StandardOpenOption.CREATE_NEW)
    }

    fun verifier(repo: Path): Path = repo.resolve("scripts/verify_dimension_gate.py")
}
