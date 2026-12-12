package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeServerBlockNoticeTest {
    @TempDir lateinit var root: Path
    private val sample = """
        package example;
        import net.minecraft.Util;
        import net.minecraft.core.BlockPos;
        import net.minecraft.network.chat.TranslatableComponent;
        import net.minecraft.world.InteractionHand;
        import net.minecraft.world.InteractionResult;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.level.material.Material;
        import net.minecraft.world.phys.BlockHitResult;

        public final class Signal extends Block {
            public Signal() { super(Properties.of(Material.STONE)); }
            @Override public InteractionResult use(BlockState state, Level level, BlockPos pos,
                    Player user, InteractionHand hand, BlockHitResult hit) {
                if (level.isClientSide) return InteractionResult.CONSUME;
                if (hand == InteractionHand.MAIN_HAND) {
                    Key info = new Key();
                    user.sendMessage(new TranslatableComponent(info.text()), Util.NIL_UUID); // keep
                } else {
                    user.sendMessage(new TranslatableComponent("notice.off"), Util.NIL_UUID);
                }
                return InteractionResult.SUCCESS;
            }
        }
        class Key { public String text() { return "notice.main"; } }
    """.trimIndent().replace("\n", "\r\n")
    private val first = "user.sendMessage(new TranslatableComponent(info.text()), Util.NIL_UUID);"
    private fun role(label: String): String {
        val path = System.getProperty("modporter.test." + label + "Manifest")
        assumeTrue(path != null, "Three independently resolved Forge SDKs required")
        val bytes = Files.readAllBytes(Path.of(requireNotNull(path)))
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "\t" + path
    }
    private fun prove(input: String, allow: Boolean = false) {
        val dir = Files.createDirectories(root.resolve("src/main/java/example"))
        val source = Files.writeString(dir.resolve("Signal.java"), input)
        val pair = role("namedResourceOld") + "\t" + role("namedResourceTarget")
        val pass = ForgeNamedResourceContracts(pair, original = role("originalNamed"),
            publisher = ForgeNativeDataLifecycle(pair, scheduling = false, notices = true))
        val planned = pass.analyze(root)
        assertEquals(input, Files.readString(source))
        val applied = pass.apply(root)
        assertEquals(planned.changes, applied.changes)
        val output = Files.readString(source)
        if (!allow) {
            assertEquals(input, output)
            assertTrue(applied.changes.isEmpty() && applied.acceptedMatches.isEmpty(), applied.toString())
            assertEquals(1, applied.refusals.size)
            return
        }
        assertTrue(applied.refusals.isEmpty() && applied.skipped.isEmpty(), applied.toString())
        assertEquals(List(3) { "forge-stock-block-use-notice" }, applied.acceptedMatches)
        assertTrue("displayClientMessage(modporter\$noticeText, false);" in output)
        assertFalse("TranslatableComponent" in output)
        assertFalse("sendSystemMessage" in output)
        assertEquals(3, output.split("Util.NIL_UUID").size)
        assertEquals(2, output.split("info.text()").size)
        assertTrue(output.indexOf("info.text()") < output.indexOf("Util.NIL_UUID"))
        assertTrue(output.indexOf("Util.NIL_UUID") < output.indexOf(".displayClientMessage("))
        assertFalse(output.replace("\r\n", "").contains('\n'))
        assertTrue("// keep" in output)
    }
    @Test fun orderedKeysAndBothArms() = prove(sample, true)
    @Test fun explicitClientBlockIsAlsoTerminal() =
        prove(sample.replace(") return InteractionResult.CONSUME;", ") { return InteractionResult.CONSUME; }"), true)
    @Test fun authoredUuidIsNotSystemAuthority() = prove(sample.replaceFirst("Util.NIL_UUID", "user.getUUID()"))
    @Test fun dynamicClientFlagCannotAuthorize() = prove(sample.replace("level.isClientSide", "level.isClientSide()"))
    @Test fun delayedClientGuardIsNotFirst() =
        prove(sample.replace("if (level.", "user.isAlive(); if (level."))
    @Test fun doNotRetypeMultipleArguments() = prove(sample.replace("info.text())", "info.text(), 7)"))
    @Test fun deferredCallsAreHeld() = prove(sample.replace(first, "Runnable next = () -> { $first };"))
    @Test fun partialConversionWouldDropTheImport() =
        prove(sample.replace("return InteractionResult.SUCCESS;", "new TranslatableComponent(\"kept\"); return InteractionResult.SUCCESS;"))
    @Test fun receiverAliasesStayUnchanged() =
        prove(sample.replace(first, "Player second = user; " + first.replace("user.", "second.")))
    @Test fun messageParameterCannotChange() = prove(sample.replace(first, "user = null; $first"))
    @Test fun additionalUseCallerDoesNotSupplyStockAuthority() =
        prove(sample + "\r\nclass Caller { void go(Signal s) { s.use(null, null, null, null, null, null); } }")
    @Test fun previousCommentRemainsAuthored() = prove(sample.replace("sendMessage(", "sendMessage(/* note */ "))
    @Test fun noCollisionWithAVisibleLocal() =
        prove(sample.replace(first, "int modporter\$noticeSender = 1; $first"))
    @Test fun authoredGettersAreNotAssumedClosedOnACast() =
        prove(sample.replace("info.text()", "((Key)info).text()"))
}

