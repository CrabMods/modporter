package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Full-protocol network synthetic-SDK positive and negative contract suite covering all 183
 * Wave 18 declarative rule contracts (55 core/datasync/handshake/login/rcon/status,
 * 44 play client-to-server packets, and 84 play server-to-client
 * packets) on `forge-1.16.5-to-forge-1.18.2`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1165To1182NetworkContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `binds all 183 Wave 18 network protocol contracts to strictly 1-to-1 class-renames rows`() {
        val raw = requireNotNull(
            Forge1165To1182Mappings::class.java.getResourceAsStream("/routes/forge1165to1182/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            cols[0] to cols[1]
        }
        val byFrom = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(183, ALL_WAVE18_1165_PAIRS.size)
        for ((from, to) in ALL_WAVE18_1165_PAIRS) {
            val actual = assertNotNull(byFrom[from], "Missing class-renames.tsv row for $from")
            assertEquals(to, actual, "Target mismatch in class-renames.tsv for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 183 Wave 18 network protocol contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave18-network-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/w18net").createDirectories()

        val groups = listOf(
            "NetworkCoreContracts" to NET_CORE_PAIRS,
            "PlayClientPacketContracts" to NET_PLAY_CLIENT_PAIRS,
            "PlayServerPacketContracts" to NET_PLAY_SERVER_PAIRS,
        )

        val generatedFiles = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.w18net;")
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

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        for ((file, pairs) in generatedFiles) {
            val out = file.readText()
            pairs.forEachIndexed { idx, (from, to) ->
                assertTrue("import $to;" in out, "Missing rewritten import $to in ${file.fileName}")
                assertFalse("import $from;" in out, "Stale import remained $from in ${file.fileName}")
                val targetSimple = to.substringAfterLast('.')
                assertTrue(
                    "public $targetSimple ref$idx;" in out || "public $to ref$idx;" in out,
                    "Expected rewritten field type $targetSimple (or $to) for ref$idx in ${file.fileName}",
                )
            }
        }

        val valRes = Forge1165To1182FmlValidationPass(ctx).analyze(modDir)
        assertEquals(0, valRes.errors.size, valRes.errors.joinToString("\n"))
    }

    @Test
    fun `leaves custom same-name classes untouched and withholds rewrites without SDK lock`() {
        val modDir = temp.resolve("wave18-network-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "NetworkManager",
            "ProtocolType",
            "DataParameter",
            "EntityDataManager",
            "CHandshakePacket",
            "CLoginStartPacket",
            "SLoginSuccessPacket",
            "CChatMessagePacket",
            "CUseEntityPacket",
            "SChunkDataPacket",
            "SSpawnMobPacket",
            "SUpdateTileEntityPacket",
            "RConConsoleSource",
            "ServerStatusResponse",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave18NetSymbols.java")
        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave18NetSymbols {")
            customNames.forEachIndexed { idx, name ->
                appendLine("    public $name local$idx;")
            }
            appendLine("}")
        }
        unrelatedFile.writeText(beforeUnrelated)

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val out = unrelatedFile.readText()
        assertEquals(beforeUnrelated, out, "Unrelated custom symbols must stay unchanged")
        assertFalse("net.minecraft." in out, out)

        val missingSdkDir = temp.resolve("wave18-missing-sdk").createDirectories()
        val missingSdkPkg = missingSdkDir.resolve("src/main/java/com/example/nosdk").createDirectories()
        val sample = missingSdkPkg.resolve("NeedsSdk.java")
        val before = """
            package com.example.nosdk;

            import net.minecraft.network.NetworkManager;

            public class NeedsSdk {
                public NetworkManager conn;
            }
        """.trimIndent() + "\n"
        sample.writeText(before)

        val noSdkResult = Forge1165To1182TypedApiPass(Forge1165SdkContext(null)).analyze(missingSdkDir)
        assertTrue(noSdkResult.changes.isEmpty(), "Missing --sdk-lock must withhold all typed API rewrites")
        assertEquals(before, sample.readText(), "Source file must stay unchanged when SDK lock is missing")
    }

    companion object {
        private val NET_CORE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.network.DebugPacketSender" to "net.minecraft.network.protocol.game.DebugPackets",
            "net.minecraft.network.INetHandler" to "net.minecraft.network.PacketListener",
            "net.minecraft.network.IPacket" to "net.minecraft.network.protocol.Packet",
            "net.minecraft.network.LegacyPingHandler" to "net.minecraft.server.network.LegacyQueryHandler",
            "net.minecraft.network.NettyCompressionDecoder" to "net.minecraft.network.CompressionDecoder",
            "net.minecraft.network.NettyCompressionEncoder" to "net.minecraft.network.CompressionEncoder",
            "net.minecraft.network.NettyEncryptingDecoder" to "net.minecraft.network.CipherDecoder",
            "net.minecraft.network.NettyEncryptingEncoder" to "net.minecraft.network.CipherEncoder",
            "net.minecraft.network.NettyEncryptionTranslator" to "net.minecraft.network.CipherBase",
            "net.minecraft.network.NettyPacketDecoder" to "net.minecraft.network.PacketDecoder",
            "net.minecraft.network.NettyPacketEncoder" to "net.minecraft.network.PacketEncoder",
            "net.minecraft.network.NettyVarint21FrameDecoder" to "net.minecraft.network.Varint21FrameDecoder",
            "net.minecraft.network.NettyVarint21FrameEncoder" to "net.minecraft.network.Varint21LengthFieldPrepender",
            "net.minecraft.network.NetworkManager" to "net.minecraft.network.Connection",
            "net.minecraft.network.NetworkSystem" to "net.minecraft.server.network.ServerConnectionListener",
            "net.minecraft.network.PacketDirection" to "net.minecraft.network.protocol.PacketFlow",
            "net.minecraft.network.PacketThreadUtil" to "net.minecraft.network.protocol.PacketUtils",
            "net.minecraft.network.ProtocolType" to "net.minecraft.network.ConnectionProtocol",
            "net.minecraft.network.RateLimitedNetworkManager" to "net.minecraft.network.RateKickingConnection",
            "net.minecraft.network.ServerStatusResponse" to "net.minecraft.network.protocol.status.ServerStatus",
            "net.minecraft.network.SkipableEncoderException" to "net.minecraft.network.SkipPacketException",
            "net.minecraft.network.ThreadQuickExitException" to "net.minecraft.server.RunningOnDifferentThreadException",
            "net.minecraft.network.datasync.DataParameter" to "net.minecraft.network.syncher.EntityDataAccessor",
            "net.minecraft.network.datasync.DataSerializers" to "net.minecraft.network.syncher.EntityDataSerializers",
            "net.minecraft.network.datasync.EntityDataManager" to "net.minecraft.network.syncher.SynchedEntityData",
            "net.minecraft.network.datasync.IDataSerializer" to "net.minecraft.network.syncher.EntityDataSerializer",
            "net.minecraft.network.handshake.IHandshakeNetHandler" to "net.minecraft.network.protocol.handshake.ServerHandshakePacketListener",
            "net.minecraft.network.handshake.ServerHandshakeNetHandler" to "net.minecraft.server.network.ServerHandshakePacketListenerImpl",
            "net.minecraft.network.handshake.client.CHandshakePacket" to "net.minecraft.network.protocol.handshake.ClientIntentionPacket",
            "net.minecraft.network.login.IServerLoginNetHandler" to "net.minecraft.network.protocol.login.ServerLoginPacketListener",
            "net.minecraft.network.login.ServerLoginNetHandler" to "net.minecraft.server.network.ServerLoginPacketListenerImpl",
            "net.minecraft.network.login.client.CCustomPayloadLoginPacket" to "net.minecraft.network.protocol.login.ServerboundCustomQueryPacket",
            "net.minecraft.network.login.client.CEncryptionResponsePacket" to "net.minecraft.network.protocol.login.ServerboundKeyPacket",
            "net.minecraft.network.login.client.CLoginStartPacket" to "net.minecraft.network.protocol.login.ServerboundHelloPacket",
            "net.minecraft.network.login.server.SCustomPayloadLoginPacket" to "net.minecraft.network.protocol.login.ClientboundCustomQueryPacket",
            "net.minecraft.network.login.server.SDisconnectLoginPacket" to "net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket",
            "net.minecraft.network.login.server.SEnableCompressionPacket" to "net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket",
            "net.minecraft.network.login.server.SEncryptionRequestPacket" to "net.minecraft.network.protocol.login.ClientboundHelloPacket",
            "net.minecraft.network.login.server.SLoginSuccessPacket" to "net.minecraft.network.protocol.login.ClientboundGameProfilePacket",
            "net.minecraft.network.play.IServerPlayNetHandler" to "net.minecraft.network.protocol.game.ServerGamePacketListener",
            "net.minecraft.network.play.ServerPlayNetHandler" to "net.minecraft.server.network.ServerGamePacketListenerImpl",
            "net.minecraft.network.rcon.ClientThread" to "net.minecraft.server.rcon.thread.RconClient",
            "net.minecraft.network.rcon.IServer" to "net.minecraft.server.ServerInterface",
            "net.minecraft.network.rcon.MainThread" to "net.minecraft.server.rcon.thread.RconThread",
            "net.minecraft.network.rcon.QueryThread" to "net.minecraft.server.rcon.thread.QueryThreadGs4",
            "net.minecraft.network.rcon.RConConsoleSource" to "net.minecraft.server.rcon.RconConsoleSource",
            "net.minecraft.network.rcon.RConOutputStream" to "net.minecraft.server.rcon.NetworkDataOutputStream",
            "net.minecraft.network.rcon.RConThread" to "net.minecraft.server.rcon.thread.GenericThread",
            "net.minecraft.network.rcon.RConUtils" to "net.minecraft.server.rcon.PktUtils",
            "net.minecraft.network.status.IServerStatusNetHandler" to "net.minecraft.network.protocol.status.ServerStatusPacketListener",
            "net.minecraft.network.status.ServerStatusNetHandler" to "net.minecraft.server.network.ServerStatusPacketListenerImpl",
            "net.minecraft.network.status.client.CPingPacket" to "net.minecraft.network.protocol.status.ServerboundPingRequestPacket",
            "net.minecraft.network.status.client.CServerQueryPacket" to "net.minecraft.network.protocol.status.ServerboundStatusRequestPacket",
            "net.minecraft.network.status.server.SPongPacket" to "net.minecraft.network.protocol.status.ClientboundPongResponsePacket",
            "net.minecraft.network.status.server.SServerInfoPacket" to "net.minecraft.network.protocol.status.ClientboundStatusResponsePacket",
        )

        private val NET_PLAY_CLIENT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.network.play.client.CAnimateHandPacket" to "net.minecraft.network.protocol.game.ServerboundSwingPacket",
            "net.minecraft.network.play.client.CChatMessagePacket" to "net.minecraft.network.protocol.game.ServerboundChatPacket",
            "net.minecraft.network.play.client.CClickWindowPacket" to "net.minecraft.network.protocol.game.ServerboundContainerClickPacket",
            "net.minecraft.network.play.client.CClientSettingsPacket" to "net.minecraft.network.protocol.game.ServerboundClientInformationPacket",
            "net.minecraft.network.play.client.CClientStatusPacket" to "net.minecraft.network.protocol.game.ServerboundClientCommandPacket",
            "net.minecraft.network.play.client.CCloseWindowPacket" to "net.minecraft.network.protocol.game.ServerboundContainerClosePacket",
            "net.minecraft.network.play.client.CConfirmTeleportPacket" to "net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket",
            "net.minecraft.network.play.client.CCreativeInventoryActionPacket" to "net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket",
            "net.minecraft.network.play.client.CCustomPayloadPacket" to "net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket",
            "net.minecraft.network.play.client.CEditBookPacket" to "net.minecraft.network.protocol.game.ServerboundEditBookPacket",
            "net.minecraft.network.play.client.CEnchantItemPacket" to "net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket",
            "net.minecraft.network.play.client.CEntityActionPacket" to "net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket",
            "net.minecraft.network.play.client.CHeldItemChangePacket" to "net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket",
            "net.minecraft.network.play.client.CInputPacket" to "net.minecraft.network.protocol.game.ServerboundPlayerInputPacket",
            "net.minecraft.network.play.client.CJigsawBlockGeneratePacket" to "net.minecraft.network.protocol.game.ServerboundJigsawGeneratePacket",
            "net.minecraft.network.play.client.CKeepAlivePacket" to "net.minecraft.network.protocol.game.ServerboundKeepAlivePacket",
            "net.minecraft.network.play.client.CLockDifficultyPacket" to "net.minecraft.network.protocol.game.ServerboundLockDifficultyPacket",
            "net.minecraft.network.play.client.CMarkRecipeSeenPacket" to "net.minecraft.network.protocol.game.ServerboundRecipeBookSeenRecipePacket",
            "net.minecraft.network.play.client.CMoveVehiclePacket" to "net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket",
            "net.minecraft.network.play.client.CPickItemPacket" to "net.minecraft.network.protocol.game.ServerboundPickItemPacket",
            "net.minecraft.network.play.client.CPlaceRecipePacket" to "net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket",
            "net.minecraft.network.play.client.CPlayerAbilitiesPacket" to "net.minecraft.network.protocol.game.ServerboundPlayerAbilitiesPacket",
            "net.minecraft.network.play.client.CPlayerDiggingPacket" to "net.minecraft.network.protocol.game.ServerboundPlayerActionPacket",
            "net.minecraft.network.play.client.CPlayerPacket" to "net.minecraft.network.protocol.game.ServerboundMovePlayerPacket",
            "net.minecraft.network.play.client.CPlayerTryUseItemOnBlockPacket" to "net.minecraft.network.protocol.game.ServerboundUseItemOnPacket",
            "net.minecraft.network.play.client.CPlayerTryUseItemPacket" to "net.minecraft.network.protocol.game.ServerboundUseItemPacket",
            "net.minecraft.network.play.client.CQueryEntityNBTPacket" to "net.minecraft.network.protocol.game.ServerboundEntityTagQuery",
            "net.minecraft.network.play.client.CQueryTileEntityNBTPacket" to "net.minecraft.network.protocol.game.ServerboundBlockEntityTagQuery",
            "net.minecraft.network.play.client.CRenameItemPacket" to "net.minecraft.network.protocol.game.ServerboundRenameItemPacket",
            "net.minecraft.network.play.client.CResourcePackStatusPacket" to "net.minecraft.network.protocol.game.ServerboundResourcePackPacket",
            "net.minecraft.network.play.client.CSeenAdvancementsPacket" to "net.minecraft.network.protocol.game.ServerboundSeenAdvancementsPacket",
            "net.minecraft.network.play.client.CSelectTradePacket" to "net.minecraft.network.protocol.game.ServerboundSelectTradePacket",
            "net.minecraft.network.play.client.CSetDifficultyPacket" to "net.minecraft.network.protocol.game.ServerboundChangeDifficultyPacket",
            "net.minecraft.network.play.client.CSpectatePacket" to "net.minecraft.network.protocol.game.ServerboundTeleportToEntityPacket",
            "net.minecraft.network.play.client.CSteerBoatPacket" to "net.minecraft.network.protocol.game.ServerboundPaddleBoatPacket",
            "net.minecraft.network.play.client.CTabCompletePacket" to "net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket",
            "net.minecraft.network.play.client.CUpdateBeaconPacket" to "net.minecraft.network.protocol.game.ServerboundSetBeaconPacket",
            "net.minecraft.network.play.client.CUpdateCommandBlockPacket" to "net.minecraft.network.protocol.game.ServerboundSetCommandBlockPacket",
            "net.minecraft.network.play.client.CUpdateJigsawBlockPacket" to "net.minecraft.network.protocol.game.ServerboundSetJigsawBlockPacket",
            "net.minecraft.network.play.client.CUpdateMinecartCommandBlockPacket" to "net.minecraft.network.protocol.game.ServerboundSetCommandMinecartPacket",
            "net.minecraft.network.play.client.CUpdateRecipeBookStatusPacket" to "net.minecraft.network.protocol.game.ServerboundRecipeBookChangeSettingsPacket",
            "net.minecraft.network.play.client.CUpdateSignPacket" to "net.minecraft.network.protocol.game.ServerboundSignUpdatePacket",
            "net.minecraft.network.play.client.CUpdateStructureBlockPacket" to "net.minecraft.network.protocol.game.ServerboundSetStructureBlockPacket",
            "net.minecraft.network.play.client.CUseEntityPacket" to "net.minecraft.network.protocol.game.ServerboundInteractPacket",
        )

        private val NET_PLAY_SERVER_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.network.play.server.SAdvancementInfoPacket" to "net.minecraft.network.protocol.game.ClientboundUpdateAdvancementsPacket",
            "net.minecraft.network.play.server.SAnimateBlockBreakPacket" to "net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket",
            "net.minecraft.network.play.server.SAnimateHandPacket" to "net.minecraft.network.protocol.game.ClientboundAnimatePacket",
            "net.minecraft.network.play.server.SBlockActionPacket" to "net.minecraft.network.protocol.game.ClientboundBlockEventPacket",
            "net.minecraft.network.play.server.SCameraPacket" to "net.minecraft.network.protocol.game.ClientboundSetCameraPacket",
            "net.minecraft.network.play.server.SChangeBlockPacket" to "net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket",
            "net.minecraft.network.play.server.SChangeGameStatePacket" to "net.minecraft.network.protocol.game.ClientboundGameEventPacket",
            "net.minecraft.network.play.server.SChatPacket" to "net.minecraft.network.protocol.game.ClientboundChatPacket",
            "net.minecraft.network.play.server.SCloseWindowPacket" to "net.minecraft.network.protocol.game.ClientboundContainerClosePacket",
            "net.minecraft.network.play.server.SCollectItemPacket" to "net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket",
            "net.minecraft.network.play.server.SCommandListPacket" to "net.minecraft.network.protocol.game.ClientboundCommandsPacket",
            "net.minecraft.network.play.server.SCooldownPacket" to "net.minecraft.network.protocol.game.ClientboundCooldownPacket",
            "net.minecraft.network.play.server.SCustomPayloadPlayPacket" to "net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket",
            "net.minecraft.network.play.server.SDestroyEntitiesPacket" to "net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket",
            "net.minecraft.network.play.server.SDisconnectPacket" to "net.minecraft.network.protocol.game.ClientboundDisconnectPacket",
            "net.minecraft.network.play.server.SDisplayObjectivePacket" to "net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket",
            "net.minecraft.network.play.server.SEntityEquipmentPacket" to "net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket",
            "net.minecraft.network.play.server.SEntityHeadLookPacket" to "net.minecraft.network.protocol.game.ClientboundRotateHeadPacket",
            "net.minecraft.network.play.server.SEntityMetadataPacket" to "net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket",
            "net.minecraft.network.play.server.SEntityPacket" to "net.minecraft.network.protocol.game.ClientboundMoveEntityPacket",
            "net.minecraft.network.play.server.SEntityPropertiesPacket" to "net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket",
            "net.minecraft.network.play.server.SEntityStatusPacket" to "net.minecraft.network.protocol.game.ClientboundEntityEventPacket",
            "net.minecraft.network.play.server.SEntityTeleportPacket" to "net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket",
            "net.minecraft.network.play.server.SEntityVelocityPacket" to "net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket",
            "net.minecraft.network.play.server.SExplosionPacket" to "net.minecraft.network.protocol.game.ClientboundExplodePacket",
            "net.minecraft.network.play.server.SHeldItemChangePacket" to "net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket",
            "net.minecraft.network.play.server.SJoinGamePacket" to "net.minecraft.network.protocol.game.ClientboundLoginPacket",
            "net.minecraft.network.play.server.SKeepAlivePacket" to "net.minecraft.network.protocol.game.ClientboundKeepAlivePacket",
            "net.minecraft.network.play.server.SMapDataPacket" to "net.minecraft.network.protocol.game.ClientboundMapItemDataPacket",
            "net.minecraft.network.play.server.SMerchantOffersPacket" to "net.minecraft.network.protocol.game.ClientboundMerchantOffersPacket",
            "net.minecraft.network.play.server.SMountEntityPacket" to "net.minecraft.network.protocol.game.ClientboundSetEntityLinkPacket",
            "net.minecraft.network.play.server.SMoveVehiclePacket" to "net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket",
            "net.minecraft.network.play.server.SMultiBlockChangePacket" to "net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket",
            "net.minecraft.network.play.server.SOpenBookWindowPacket" to "net.minecraft.network.protocol.game.ClientboundOpenBookPacket",
            "net.minecraft.network.play.server.SOpenHorseWindowPacket" to "net.minecraft.network.protocol.game.ClientboundHorseScreenOpenPacket",
            "net.minecraft.network.play.server.SOpenSignMenuPacket" to "net.minecraft.network.protocol.game.ClientboundOpenSignEditorPacket",
            "net.minecraft.network.play.server.SOpenWindowPacket" to "net.minecraft.network.protocol.game.ClientboundOpenScreenPacket",
            "net.minecraft.network.play.server.SPlaceGhostRecipePacket" to "net.minecraft.network.protocol.game.ClientboundPlaceGhostRecipePacket",
            "net.minecraft.network.play.server.SPlayEntityEffectPacket" to "net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket",
            "net.minecraft.network.play.server.SPlaySoundEffectPacket" to "net.minecraft.network.protocol.game.ClientboundSoundPacket",
            "net.minecraft.network.play.server.SPlaySoundEventPacket" to "net.minecraft.network.protocol.game.ClientboundLevelEventPacket",
            "net.minecraft.network.play.server.SPlaySoundPacket" to "net.minecraft.network.protocol.game.ClientboundCustomSoundPacket",
            "net.minecraft.network.play.server.SPlayerAbilitiesPacket" to "net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket",
            "net.minecraft.network.play.server.SPlayerDiggingPacket" to "net.minecraft.network.protocol.game.ClientboundBlockBreakAckPacket",
            "net.minecraft.network.play.server.SPlayerListHeaderFooterPacket" to "net.minecraft.network.protocol.game.ClientboundTabListPacket",
            "net.minecraft.network.play.server.SPlayerListItemPacket" to "net.minecraft.network.protocol.game.ClientboundPlayerInfoPacket",
            "net.minecraft.network.play.server.SPlayerLookPacket" to "net.minecraft.network.protocol.game.ClientboundPlayerLookAtPacket",
            "net.minecraft.network.play.server.SPlayerPositionLookPacket" to "net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket",
            "net.minecraft.network.play.server.SQueryNBTResponsePacket" to "net.minecraft.network.protocol.game.ClientboundTagQueryPacket",
            "net.minecraft.network.play.server.SRecipeBookPacket" to "net.minecraft.network.protocol.game.ClientboundRecipePacket",
            "net.minecraft.network.play.server.SRemoveEntityEffectPacket" to "net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket",
            "net.minecraft.network.play.server.SRespawnPacket" to "net.minecraft.network.protocol.game.ClientboundRespawnPacket",
            "net.minecraft.network.play.server.SScoreboardObjectivePacket" to "net.minecraft.network.protocol.game.ClientboundSetObjectivePacket",
            "net.minecraft.network.play.server.SSelectAdvancementsTabPacket" to "net.minecraft.network.protocol.game.ClientboundSelectAdvancementsTabPacket",
            "net.minecraft.network.play.server.SSendResourcePackPacket" to "net.minecraft.network.protocol.game.ClientboundResourcePackPacket",
            "net.minecraft.network.play.server.SServerDifficultyPacket" to "net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket",
            "net.minecraft.network.play.server.SSetExperiencePacket" to "net.minecraft.network.protocol.game.ClientboundSetExperiencePacket",
            "net.minecraft.network.play.server.SSetPassengersPacket" to "net.minecraft.network.protocol.game.ClientboundSetPassengersPacket",
            "net.minecraft.network.play.server.SSetSlotPacket" to "net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket",
            "net.minecraft.network.play.server.SSpawnExperienceOrbPacket" to "net.minecraft.network.protocol.game.ClientboundAddExperienceOrbPacket",
            "net.minecraft.network.play.server.SSpawnMobPacket" to "net.minecraft.network.protocol.game.ClientboundAddMobPacket",
            "net.minecraft.network.play.server.SSpawnMovingSoundEffectPacket" to "net.minecraft.network.protocol.game.ClientboundSoundEntityPacket",
            "net.minecraft.network.play.server.SSpawnObjectPacket" to "net.minecraft.network.protocol.game.ClientboundAddEntityPacket",
            "net.minecraft.network.play.server.SSpawnPaintingPacket" to "net.minecraft.network.protocol.game.ClientboundAddPaintingPacket",
            "net.minecraft.network.play.server.SSpawnParticlePacket" to "net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket",
            "net.minecraft.network.play.server.SSpawnPlayerPacket" to "net.minecraft.network.protocol.game.ClientboundAddPlayerPacket",
            "net.minecraft.network.play.server.SStatisticsPacket" to "net.minecraft.network.protocol.game.ClientboundAwardStatsPacket",
            "net.minecraft.network.play.server.SStopSoundPacket" to "net.minecraft.network.protocol.game.ClientboundStopSoundPacket",
            "net.minecraft.network.play.server.STabCompletePacket" to "net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket",
            "net.minecraft.network.play.server.STagsListPacket" to "net.minecraft.network.protocol.game.ClientboundUpdateTagsPacket",
            "net.minecraft.network.play.server.STeamsPacket" to "net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket",
            "net.minecraft.network.play.server.SUnloadChunkPacket" to "net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket",
            "net.minecraft.network.play.server.SUpdateBossInfoPacket" to "net.minecraft.network.protocol.game.ClientboundBossEventPacket",
            "net.minecraft.network.play.server.SUpdateChunkPositionPacket" to "net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket",
            "net.minecraft.network.play.server.SUpdateHealthPacket" to "net.minecraft.network.protocol.game.ClientboundSetHealthPacket",
            "net.minecraft.network.play.server.SUpdateLightPacket" to "net.minecraft.network.protocol.game.ClientboundLightUpdatePacket",
            "net.minecraft.network.play.server.SUpdateRecipesPacket" to "net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket",
            "net.minecraft.network.play.server.SUpdateScorePacket" to "net.minecraft.network.protocol.game.ClientboundSetScorePacket",
            "net.minecraft.network.play.server.SUpdateTileEntityPacket" to "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket",
            "net.minecraft.network.play.server.SUpdateTimePacket" to "net.minecraft.network.protocol.game.ClientboundSetTimePacket",
            "net.minecraft.network.play.server.SUpdateViewDistancePacket" to "net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket",
            "net.minecraft.network.play.server.SWindowItemsPacket" to "net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket",
            "net.minecraft.network.play.server.SWindowPropertyPacket" to "net.minecraft.network.protocol.game.ClientboundContainerSetDataPacket",
            "net.minecraft.network.play.server.SWorldSpawnChangedPacket" to "net.minecraft.network.protocol.game.ClientboundSetDefaultSpawnPositionPacket",
        )

        private val ALL_WAVE18_1165_PAIRS: List<Pair<String, String>> =
            NET_CORE_PAIRS + NET_PLAY_CLIENT_PAIRS + NET_PLAY_SERVER_PAIRS

        private val sdkTempRoot: Path by lazy {
            Files.createTempDirectory("modporter-f1165-w18-net-contracts-sdk-").also { it.toFile().deleteOnExit() }
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("sdk").createDirectories()
            val srcSources = ALL_WAVE18_1165_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE18_1165_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.16.5"), dir.resolve("forge-1.16.5-w18-net.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.18.2"), dir.resolve("forge-1.18.2-w18-net.jar"), dstSources)
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.16.5-to-forge-1.18.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.16.5"),
                PlatformCoordinate("forge", "1.18.2"),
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
            assertTrue(ok, "Synthetic Forge 1.16.5/1.18.2 Wave 18 SDK stub compilation failed for $outJar")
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
