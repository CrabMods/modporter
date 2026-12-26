package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Synthetic-SDK positive and negative contract suite covering all 148 Wave 12 declarative
 * rule contracts (16 particle, 34 world/biome/server/util, and 98 login/status/play network
 * packet top-level types) on `forge-1.8.9-to-forge-1.12.2`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles do not block Windows cleanup.
 */
class Forge189To1122PacketsAndSubsystemsContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `class-moves table binds all 148 Wave 12 top-level particle, world, server, and packet contracts as strictly 1-to-1 renames`() {
        val raw = requireNotNull(
            Forge189ApiRules::class.java.getResourceAsStream("/routes/forge189to1122/forge189-1122-class-moves.tsv"),
        ).bufferedReader(StandardCharsets.UTF_8).use { it.readLines() }
        val rows = raw
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                val cols = line.split('\t')
                cols[0] to cols[1]
            }
        val moveMap = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(148, ALL_WAVE12_PAIRS.size)
        for ((from, to) in ALL_WAVE12_PAIRS) {
            assertEquals(to, moveMap[from], "Expected exact 1.8.9 -> 1.12.2 class move for $from")
            assertEquals(1, targets.count { it == to }, "Expected strictly 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 148 Wave 12 particle, world, server, and packet contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave12-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/w12").createDirectories()

        val groups = listOf(
            "ParticleSubsystemContracts" to PARTICLE_PAIRS,
            "WorldServerUtilSubsystemContracts" to WORLD_SERVER_UTIL_PAIRS,
            "LoginStatusPacketContracts" to LOGIN_STATUS_PACKET_PAIRS,
            "PlayClientPacketContracts" to PLAY_CLIENT_PACKET_PAIRS,
            "PlayServerPacketContracts" to PLAY_SERVER_PACKET_PAIRS,
        )

        val generated = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.w12;")
                    appendLine()
                    for ((from, _) in pairs) {
                        appendLine("import $from;")
                    }
                    appendLine()
                    appendLine("public class $className {")
                    pairs.forEachIndexed { idx, (from, _) ->
                        val simple = from.substringAfterLast('.')
                        appendLine("    public $simple ref$idx;")
                    }
                    appendLine("}")
                },
            )
            file to pairs
        }

        val result = Forge189To1122TypedApiPass(syntheticSdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        for ((file, pairs) in generated) {
            val out = file.readText()
            pairs.forEachIndexed { idx, (from, to) ->
                assertTrue(to in out, "Missing rewritten target $to for ref$idx in ${file.fileName}")
                assertFalse("import $from;" in out, "Stale source import $from remained in ${file.fileName}")
                val fromSimple = from.substringAfterLast('.')
                val toSimple = to.substringAfterLast('.')
                if (fromSimple != toSimple) {
                    assertFalse(
                        "public $fromSimple ref$idx;" in out,
                        "Stale source field type $fromSimple remained for ref$idx in ${file.fileName}",
                    )
                }
            }
        }
    }

    @Test
    fun `leaves unrelated custom classes sharing Wave 12 1_8_9 simple names untouched`() {
        val modDir = temp.resolve("wave12-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "EntityAuraFX",
            "EntityFirework",
            "MobAppearance",
            "ServerCommand",
            "BanEntry",
            "BanList",
            "Cartesian",
            "Vec4b",
            "BiomeGenHills",
            "ChunkProviderEnd",
            "C00PacketLoginStart",
            "C08PacketPlayerBlockPlacement",
            "S21PacketChunkData",
            "S45PacketTitle",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave12Symbols.java")
        unrelatedFile.writeText(
            buildString {
                appendLine("package com.example.use;")
                appendLine()
                for (name in customNames) {
                    appendLine("import com.example.custom.$name;")
                }
                appendLine()
                appendLine("public class CustomWave12Symbols {")
                customNames.forEachIndexed { idx, name ->
                    appendLine("    public $name local$idx;")
                }
                appendLine("}")
            },
        )

        val result = Forge189To1122TypedApiPass(syntheticSdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val out = unrelatedFile.readText()
        for (name in customNames) {
            assertTrue("import com.example.custom.$name;" in out, out)
        }
        assertFalse("ParticleSuspendedTown" in out, out)
        assertFalse("ParticleFirework" in out, out)
        assertFalse("PendingCommand" in out, out)
        assertFalse("UserListEntryBan" in out, out)
        assertFalse("MapDecoration" in out, out)
        assertFalse("ChunkGeneratorEnd" in out, out)
        assertFalse("CPacketLoginStart" in out, out)
        assertFalse("CPacketPlayerTryUseItemOnBlock" in out, out)
        assertFalse("SPacketChunkData" in out, out)
        assertFalse("SPacketTitle" in out, out)
    }

    companion object {
        private val PARTICLE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.client.particle.EntityAuraFX" to "net.minecraft.client.particle.ParticleSuspendedTown",
            "net.minecraft.client.particle.EntityCritFX" to "net.minecraft.client.particle.ParticleSmokeLarge",
            "net.minecraft.client.particle.EntityEnchantmentTableParticleFX" to "net.minecraft.client.particle.ParticleEnchantmentTable",
            "net.minecraft.client.particle.EntityFirework" to "net.minecraft.client.particle.ParticleFirework",
            "net.minecraft.client.particle.EntityFishWakeFX" to "net.minecraft.client.particle.ParticleWaterWake",
            "net.minecraft.client.particle.EntityFootStepFX" to "net.minecraft.client.particle.ParticleFootStep",
            "net.minecraft.client.particle.EntityHugeExplodeFX" to "net.minecraft.client.particle.ParticleExplosionHuge",
            "net.minecraft.client.particle.EntityLargeExplodeFX" to "net.minecraft.client.particle.ParticleExplosionLarge",
            "net.minecraft.client.particle.EntityNoteFX" to "net.minecraft.client.particle.ParticleNote",
            "net.minecraft.client.particle.EntityParticleEmitter" to "net.minecraft.client.particle.ParticleEmitter",
            "net.minecraft.client.particle.EntityPickupFX" to "net.minecraft.client.particle.ParticleItemPickup",
            "net.minecraft.client.particle.EntityRainFX" to "net.minecraft.client.particle.ParticleRain",
            "net.minecraft.client.particle.EntitySnowShovelFX" to "net.minecraft.client.particle.ParticleSnowShovel",
            "net.minecraft.client.particle.EntitySplashFX" to "net.minecraft.client.particle.ParticleSplash",
            "net.minecraft.client.particle.EntitySuspendFX" to "net.minecraft.client.particle.ParticleSuspend",
            "net.minecraft.client.particle.MobAppearance" to "net.minecraft.client.particle.ParticleMobAppearance",
        )

        private val WORLD_SERVER_UTIL_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.command.ServerCommand" to "net.minecraft.server.dedicated.PendingCommand",
            "net.minecraft.network.PingResponseHandler" to "net.minecraft.network.LegacyPingHandler",
            "net.minecraft.scoreboard.GoalColor" to "net.minecraft.scoreboard.ScoreCriteriaColored",
            "net.minecraft.server.management.BanEntry" to "net.minecraft.server.management.UserListEntryBan",
            "net.minecraft.server.management.BanList" to "net.minecraft.server.management.UserListIPBans",
            "net.minecraft.server.management.IPBanEntry" to "net.minecraft.server.management.UserListIPBansEntry",
            "net.minecraft.server.management.LowerStringMap" to "net.minecraft.util.LowerStringMap",
            "net.minecraft.stats.ObjectiveStat" to "net.minecraft.scoreboard.ScoreCriteriaStat",
            "net.minecraft.stats.StatisticsFile" to "net.minecraft.stats.StatisticsManagerServer",
            "net.minecraft.util.Cartesian" to "net.minecraft.util.math.Cartesian",
            "net.minecraft.util.ChatComponentScore" to "net.minecraft.util.text.TextComponentScore",
            "net.minecraft.util.ChatComponentSelector" to "net.minecraft.util.text.TextComponentSelector",
            "net.minecraft.util.MessageDeserializer" to "net.minecraft.network.NettyPacketDecoder",
            "net.minecraft.util.MessageSerializer" to "net.minecraft.network.NettyPacketEncoder",
            "net.minecraft.util.RegistryDefaulted" to "net.minecraft.util.registry.RegistryDefaulted",
            "net.minecraft.util.RegistryNamespacedDefaultedByKey" to "net.minecraft.util.registry.RegistryNamespacedDefaultedByKey",
            "net.minecraft.util.StringTranslate" to "net.minecraft.util.text.translation.LanguageMap",
            "net.minecraft.util.Vec4b" to "net.minecraft.world.storage.MapDecoration",
            "net.minecraft.util.Vector3d" to "net.minecraft.client.renderer.Vector3d",
            "net.minecraft.world.WorldManager" to "net.minecraft.world.ServerWorldEventHandler",
            "net.minecraft.world.biome.BiomeGenHills" to "net.minecraft.world.biome.BiomeHills",
            "net.minecraft.world.biome.BiomeGenJungle" to "net.minecraft.world.biome.BiomeJungle",
            "net.minecraft.world.biome.BiomeGenMesa" to "net.minecraft.world.biome.BiomeMesa",
            "net.minecraft.world.biome.BiomeGenSavanna" to "net.minecraft.world.biome.BiomeSavanna",
            "net.minecraft.world.biome.BiomeGenSnow" to "net.minecraft.world.biome.BiomeSnow",
            "net.minecraft.world.biome.BiomeGenTaiga" to "net.minecraft.world.biome.BiomeTaiga",
            "net.minecraft.world.biome.WorldChunkManagerHell" to "net.minecraft.world.biome.BiomeProviderSingle",
            "net.minecraft.world.demo.DemoWorldManager" to "net.minecraft.server.management.DemoPlayerInteractionManager",
            "net.minecraft.world.demo.DemoWorldServer" to "net.minecraft.world.WorldServerDemo",
            "net.minecraft.world.gen.ChunkProviderDebug" to "net.minecraft.world.gen.ChunkGeneratorDebug",
            "net.minecraft.world.gen.ChunkProviderEnd" to "net.minecraft.world.gen.ChunkGeneratorEnd",
            "net.minecraft.world.gen.ChunkProviderSettings" to "net.minecraft.world.gen.ChunkGeneratorSettings",
            "net.minecraft.world.gen.feature.WorldGenForest" to "net.minecraft.world.gen.feature.WorldGenBirchTree",
            "net.minecraft.world.pathfinder.SwimNodeProcessor" to "net.minecraft.pathfinding.SwimNodeProcessor",
        )

        private val LOGIN_STATUS_PACKET_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.network.login.client.C00PacketLoginStart" to "net.minecraft.network.login.client.CPacketLoginStart",
            "net.minecraft.network.login.client.C01PacketEncryptionResponse" to "net.minecraft.network.login.client.CPacketEncryptionResponse",
            "net.minecraft.network.login.server.S00PacketDisconnect" to "net.minecraft.network.login.server.SPacketDisconnect",
            "net.minecraft.network.login.server.S01PacketEncryptionRequest" to "net.minecraft.network.login.server.SPacketEncryptionRequest",
            "net.minecraft.network.login.server.S02PacketLoginSuccess" to "net.minecraft.network.login.server.SPacketLoginSuccess",
            "net.minecraft.network.login.server.S03PacketEnableCompression" to "net.minecraft.network.login.server.SPacketEnableCompression",
            "net.minecraft.network.status.client.C01PacketPing" to "net.minecraft.network.status.client.CPacketPing",
            "net.minecraft.network.status.server.S00PacketServerInfo" to "net.minecraft.network.status.server.SPacketServerInfo",
            "net.minecraft.network.status.server.S01PacketPong" to "net.minecraft.network.status.server.SPacketPong",
        )

        private val PLAY_CLIENT_PACKET_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.network.play.client.C00PacketKeepAlive" to "net.minecraft.network.play.client.CPacketKeepAlive",
            "net.minecraft.network.play.client.C01PacketChatMessage" to "net.minecraft.network.play.client.CPacketChatMessage",
            "net.minecraft.network.play.client.C02PacketUseEntity" to "net.minecraft.network.play.client.CPacketUseEntity",
            "net.minecraft.network.play.client.C03PacketPlayer" to "net.minecraft.network.play.client.CPacketPlayer",
            "net.minecraft.network.play.client.C07PacketPlayerDigging" to "net.minecraft.network.play.client.CPacketPlayerDigging",
            "net.minecraft.network.play.client.C08PacketPlayerBlockPlacement" to "net.minecraft.network.play.client.CPacketPlayerTryUseItemOnBlock",
            "net.minecraft.network.play.client.C09PacketHeldItemChange" to "net.minecraft.network.play.client.CPacketHeldItemChange",
            "net.minecraft.network.play.client.C0BPacketEntityAction" to "net.minecraft.network.play.client.CPacketEntityAction",
            "net.minecraft.network.play.client.C0CPacketInput" to "net.minecraft.network.play.client.CPacketInput",
            "net.minecraft.network.play.client.C0DPacketCloseWindow" to "net.minecraft.network.play.client.CPacketCloseWindow",
            "net.minecraft.network.play.client.C0EPacketClickWindow" to "net.minecraft.network.play.client.CPacketClickWindow",
            "net.minecraft.network.play.client.C0FPacketConfirmTransaction" to "net.minecraft.network.play.client.CPacketConfirmTransaction",
            "net.minecraft.network.play.client.C10PacketCreativeInventoryAction" to "net.minecraft.network.play.client.CPacketCreativeInventoryAction",
            "net.minecraft.network.play.client.C11PacketEnchantItem" to "net.minecraft.network.play.client.CPacketEnchantItem",
            "net.minecraft.network.play.client.C12PacketUpdateSign" to "net.minecraft.network.play.client.CPacketUpdateSign",
            "net.minecraft.network.play.client.C13PacketPlayerAbilities" to "net.minecraft.network.play.client.CPacketPlayerAbilities",
            "net.minecraft.network.play.client.C14PacketTabComplete" to "net.minecraft.network.play.client.CPacketTabComplete",
            "net.minecraft.network.play.client.C15PacketClientSettings" to "net.minecraft.network.play.client.CPacketClientSettings",
            "net.minecraft.network.play.client.C16PacketClientStatus" to "net.minecraft.network.play.client.CPacketClientStatus",
            "net.minecraft.network.play.client.C17PacketCustomPayload" to "net.minecraft.network.play.client.CPacketCustomPayload",
            "net.minecraft.network.play.client.C18PacketSpectate" to "net.minecraft.network.play.client.CPacketSpectate",
            "net.minecraft.network.play.client.C19PacketResourcePackStatus" to "net.minecraft.network.play.client.CPacketResourcePackStatus",
        )

        private val PLAY_SERVER_PACKET_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.network.play.server.S00PacketKeepAlive" to "net.minecraft.network.play.server.SPacketKeepAlive",
            "net.minecraft.network.play.server.S01PacketJoinGame" to "net.minecraft.network.play.server.SPacketJoinGame",
            "net.minecraft.network.play.server.S02PacketChat" to "net.minecraft.network.play.server.SPacketChat",
            "net.minecraft.network.play.server.S03PacketTimeUpdate" to "net.minecraft.network.play.server.SPacketTimeUpdate",
            "net.minecraft.network.play.server.S04PacketEntityEquipment" to "net.minecraft.network.play.server.SPacketEntityEquipment",
            "net.minecraft.network.play.server.S05PacketSpawnPosition" to "net.minecraft.network.play.server.SPacketSpawnPosition",
            "net.minecraft.network.play.server.S06PacketUpdateHealth" to "net.minecraft.network.play.server.SPacketUpdateHealth",
            "net.minecraft.network.play.server.S07PacketRespawn" to "net.minecraft.network.play.server.SPacketRespawn",
            "net.minecraft.network.play.server.S08PacketPlayerPosLook" to "net.minecraft.network.play.server.SPacketPlayerPosLook",
            "net.minecraft.network.play.server.S09PacketHeldItemChange" to "net.minecraft.network.play.server.SPacketHeldItemChange",
            "net.minecraft.network.play.server.S0APacketUseBed" to "net.minecraft.network.play.server.SPacketUseBed",
            "net.minecraft.network.play.server.S0BPacketAnimation" to "net.minecraft.network.play.server.SPacketAnimation",
            "net.minecraft.network.play.server.S0CPacketSpawnPlayer" to "net.minecraft.network.play.server.SPacketSpawnPlayer",
            "net.minecraft.network.play.server.S0DPacketCollectItem" to "net.minecraft.network.play.server.SPacketCollectItem",
            "net.minecraft.network.play.server.S0EPacketSpawnObject" to "net.minecraft.network.play.server.SPacketSpawnObject",
            "net.minecraft.network.play.server.S0FPacketSpawnMob" to "net.minecraft.network.play.server.SPacketSpawnMob",
            "net.minecraft.network.play.server.S10PacketSpawnPainting" to "net.minecraft.network.play.server.SPacketSpawnPainting",
            "net.minecraft.network.play.server.S11PacketSpawnExperienceOrb" to "net.minecraft.network.play.server.SPacketSpawnExperienceOrb",
            "net.minecraft.network.play.server.S12PacketEntityVelocity" to "net.minecraft.network.play.server.SPacketEntityVelocity",
            "net.minecraft.network.play.server.S13PacketDestroyEntities" to "net.minecraft.network.play.server.SPacketDestroyEntities",
            "net.minecraft.network.play.server.S14PacketEntity" to "net.minecraft.network.play.server.SPacketEntity",
            "net.minecraft.network.play.server.S18PacketEntityTeleport" to "net.minecraft.network.play.server.SPacketEntityTeleport",
            "net.minecraft.network.play.server.S19PacketEntityHeadLook" to "net.minecraft.network.play.server.SPacketEntityHeadLook",
            "net.minecraft.network.play.server.S19PacketEntityStatus" to "net.minecraft.network.play.server.SPacketEntityStatus",
            "net.minecraft.network.play.server.S1BPacketEntityAttach" to "net.minecraft.network.play.server.SPacketEntityAttach",
            "net.minecraft.network.play.server.S1CPacketEntityMetadata" to "net.minecraft.network.play.server.SPacketEntityMetadata",
            "net.minecraft.network.play.server.S1DPacketEntityEffect" to "net.minecraft.network.play.server.SPacketEntityEffect",
            "net.minecraft.network.play.server.S1EPacketRemoveEntityEffect" to "net.minecraft.network.play.server.SPacketRemoveEntityEffect",
            "net.minecraft.network.play.server.S1FPacketSetExperience" to "net.minecraft.network.play.server.SPacketSetExperience",
            "net.minecraft.network.play.server.S20PacketEntityProperties" to "net.minecraft.network.play.server.SPacketEntityProperties",
            "net.minecraft.network.play.server.S21PacketChunkData" to "net.minecraft.network.play.server.SPacketChunkData",
            "net.minecraft.network.play.server.S22PacketMultiBlockChange" to "net.minecraft.network.play.server.SPacketMultiBlockChange",
            "net.minecraft.network.play.server.S23PacketBlockChange" to "net.minecraft.network.play.server.SPacketBlockChange",
            "net.minecraft.network.play.server.S24PacketBlockAction" to "net.minecraft.network.play.server.SPacketBlockAction",
            "net.minecraft.network.play.server.S25PacketBlockBreakAnim" to "net.minecraft.network.play.server.SPacketBlockBreakAnim",
            "net.minecraft.network.play.server.S27PacketExplosion" to "net.minecraft.network.play.server.SPacketExplosion",
            "net.minecraft.network.play.server.S28PacketEffect" to "net.minecraft.network.play.server.SPacketEffect",
            "net.minecraft.network.play.server.S29PacketSoundEffect" to "net.minecraft.network.play.server.SPacketSoundEffect",
            "net.minecraft.network.play.server.S2APacketParticles" to "net.minecraft.network.play.server.SPacketParticles",
            "net.minecraft.network.play.server.S2BPacketChangeGameState" to "net.minecraft.network.play.server.SPacketChangeGameState",
            "net.minecraft.network.play.server.S2CPacketSpawnGlobalEntity" to "net.minecraft.network.play.server.SPacketSpawnGlobalEntity",
            "net.minecraft.network.play.server.S2DPacketOpenWindow" to "net.minecraft.network.play.server.SPacketOpenWindow",
            "net.minecraft.network.play.server.S2EPacketCloseWindow" to "net.minecraft.network.play.server.SPacketCloseWindow",
            "net.minecraft.network.play.server.S2FPacketSetSlot" to "net.minecraft.network.play.server.SPacketSetSlot",
            "net.minecraft.network.play.server.S30PacketWindowItems" to "net.minecraft.network.play.server.SPacketWindowItems",
            "net.minecraft.network.play.server.S31PacketWindowProperty" to "net.minecraft.network.play.server.SPacketWindowProperty",
            "net.minecraft.network.play.server.S32PacketConfirmTransaction" to "net.minecraft.network.play.server.SPacketConfirmTransaction",
            "net.minecraft.network.play.server.S34PacketMaps" to "net.minecraft.network.play.server.SPacketMaps",
            "net.minecraft.network.play.server.S35PacketUpdateTileEntity" to "net.minecraft.network.play.server.SPacketUpdateTileEntity",
            "net.minecraft.network.play.server.S36PacketSignEditorOpen" to "net.minecraft.network.play.server.SPacketSignEditorOpen",
            "net.minecraft.network.play.server.S37PacketStatistics" to "net.minecraft.network.play.server.SPacketStatistics",
            "net.minecraft.network.play.server.S38PacketPlayerListItem" to "net.minecraft.network.play.server.SPacketPlayerListItem",
            "net.minecraft.network.play.server.S39PacketPlayerAbilities" to "net.minecraft.network.play.server.SPacketPlayerAbilities",
            "net.minecraft.network.play.server.S3APacketTabComplete" to "net.minecraft.network.play.server.SPacketTabComplete",
            "net.minecraft.network.play.server.S3BPacketScoreboardObjective" to "net.minecraft.network.play.server.SPacketScoreboardObjective",
            "net.minecraft.network.play.server.S3CPacketUpdateScore" to "net.minecraft.network.play.server.SPacketUpdateScore",
            "net.minecraft.network.play.server.S3DPacketDisplayScoreboard" to "net.minecraft.network.play.server.SPacketDisplayObjective",
            "net.minecraft.network.play.server.S3EPacketTeams" to "net.minecraft.network.play.server.SPacketTeams",
            "net.minecraft.network.play.server.S3FPacketCustomPayload" to "net.minecraft.network.play.server.SPacketCustomPayload",
            "net.minecraft.network.play.server.S40PacketDisconnect" to "net.minecraft.network.play.server.SPacketDisconnect",
            "net.minecraft.network.play.server.S41PacketServerDifficulty" to "net.minecraft.network.play.server.SPacketServerDifficulty",
            "net.minecraft.network.play.server.S42PacketCombatEvent" to "net.minecraft.network.play.server.SPacketCombatEvent",
            "net.minecraft.network.play.server.S43PacketCamera" to "net.minecraft.network.play.server.SPacketCamera",
            "net.minecraft.network.play.server.S44PacketWorldBorder" to "net.minecraft.network.play.server.SPacketWorldBorder",
            "net.minecraft.network.play.server.S45PacketTitle" to "net.minecraft.network.play.server.SPacketTitle",
            "net.minecraft.network.play.server.S47PacketPlayerListHeaderFooter" to "net.minecraft.network.play.server.SPacketPlayerListHeaderFooter",
            "net.minecraft.network.play.server.S48PacketResourcePackSend" to "net.minecraft.network.play.server.SPacketResourcePackSend",
        )

        private val ALL_WAVE12_PAIRS: List<Pair<String, String>> =
            PARTICLE_PAIRS + WORLD_SERVER_UTIL_PAIRS + LOGIN_STATUS_PACKET_PAIRS + PLAY_CLIENT_PACKET_PAIRS + PLAY_SERVER_PACKET_PAIRS

        // Forge189TypedEngine holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f189-packets-subsystems-sdk-").also { it.toFile().deleteOnExit() }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcSources = ALL_WAVE12_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE12_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.8.9"), dir.resolve("forge-1.8.9-wave12.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.12.2"), dir.resolve("forge-1.12.2-wave12.jar"), dstSources)
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.8.9-to-forge-1.12.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.8.9"),
                PlatformCoordinate("forge", "1.12.2"),
            )
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            requireNotNull(SdkPair.resolve(lock, ctx))
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic Forge 1.8.9/1.12.2 Wave 12 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }

        private fun sha256(path: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it) }
    }
}
