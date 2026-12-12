package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Pipeline
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeNoticeHandoffTest {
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
    private fun role(label: String): String {
        val path = System.getProperty("modporter.test." + label + "Manifest")
        assumeTrue(path != null, "Three independently resolved Forge SDKs required")
        val bytes = Files.readAllBytes(Path.of(requireNotNull(path)))
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "\t" + path
    }

    private val signal get() = root.resolve("src/main/java/example/Signal.java")
    private fun install(extra: String = ""): ForgeNamedResourceContracts {
        Files.createDirectories(signal.parent)
        Files.writeString(signal, sample)
        if (extra.isNotEmpty()) Files.writeString(signal.resolveSibling("Another.java"), """
            package example;
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.TranslatableComponent;
            final class Another { $extra }
        """.trimIndent())
        val pair = role("namedResourceOld") + "\t" + role("namedResourceTarget")
        return ForgeNamedResourceContracts(pair, original = role("originalNamed"),
            publisher = ForgeNativeDataLifecycle(pair, scheduling = false, notices = true))
    }

    @Test fun previewIsAdvisoryAndReusesNoInvocationState() {
        val owner = install()
        val legacy = LegacyChatFactories(owner)
        val old = LegacyChatFactories().analyze(root)
        assertTrue(old.skipped.single().contains("unproved parameter receiver"))
        val passes = listOf(owner, legacy)
        val dry = Pipeline(passes, dryRun = true).run(root)
        assertEquals(3, dry.totalChanges, dry.toString())
        assertEquals(0, dry.totalErrors + dry.totalSkipped)
        assertEquals(sample, Files.readString(signal))
        assertEquals(1, legacy.analyze(root, dry.passResults.take(1)).errorCount)
        val applied = Pipeline(passes).run(root)
        assertEquals(dry.passResults, applied.passResults)
        assertTrue(".displayClientMessage(" in Files.readString(signal))
        assertEquals(1, legacy.analyze(root, dry.passResults.take(1)).errorCount)
    }

    @Test fun absentAmbiguousConflictingOrDifferentProjectPlansCannotAuthorize() {
        val owner = install()
        val legacy = LegacyChatFactories(owner)
        val plan = owner.analyze(root)
        assertEquals(3, plan.changeCount)
        for (previous in listOf(emptyList(), listOf(plan, plan), listOf(plan.copy(changes = plan.changes.drop(1))),
                listOf(plan, plan.copy(passName = "competing pass")),
                listOf(plan.copy(hiddenRuleChanges = mapOf("hidden" to 1))),
                listOf(plan.copy(errors = listOf("an earlier error"))))) {
            assertEquals(1, legacy.analyze(root, previous).errorCount)
        }
        assertEquals(1, legacy.analyze(root.resolve("other"), listOf(plan)).errorCount)
        assertEquals(0, legacy.analyze(root, listOf(plan)).errorCount)
        assertEquals(sample, Files.readString(signal))
        owner.finishProject(root)
        assertEquals(1, legacy.analyze(root, listOf(plan)).errorCount)
    }

    @Test fun wholeGraphAndPreimageAreRechecked() {
        val owner = install()
        val legacy = LegacyChatFactories(owner)
        val plan = owner.analyze(root)
        assertEquals(3, plan.changeCount)
        val extra = Files.writeString(signal.resolveSibling("New.java"), "package example; class New {}")
        assertEquals(1, legacy.analyze(root, listOf(plan)).errorCount)
        Files.delete(extra)
        Files.writeString(signal, sample + " // another process")
        assertEquals(1, legacy.analyze(root, listOf(plan)).errorCount)
        assertEquals(sample + " // another process", Files.readString(signal))
    }

    @Test fun doesNotHideAnUnrelatedUnsafeConstructor() {
        val owner = install("""
            interface Sink { void accept(Component part); }
            void call(Sink sink) { sink.accept(new TranslatableComponent("unsafe")); }
        """.trimIndent())
        val other = signal.resolveSibling("Another.java")
        val before = Files.readString(other)
        val legacy = LegacyChatFactories(owner)
        val dry = Pipeline(listOf(owner, legacy), dryRun = true).run(root)
        assertEquals(3, dry.totalChanges, dry.toString())
        assertEquals(0, dry.totalErrors)
        val held = dry.passResults.last().skipped.single()
        assertTrue("Another.java" in held && "unproved parameter receiver" in held)
        assertEquals(sample, Files.readString(signal))
        assertEquals(before, Files.readString(other))
    }

    @Test fun doesNotHideAnUnrelatedSafeConstructor() {
        val owner = install("""String read() { return Component.Serializer.toJson(new TranslatableComponent("safe")); }""")
        val passes = listOf(owner, LegacyChatFactories(owner))
        val dry = Pipeline(passes, dryRun = true).run(root)
        val other = signal.resolveSibling("Another.java")
        assertEquals(4, dry.totalChanges, dry.toString())
        assertEquals(0, dry.totalErrors)
        assertEquals(other, dry.passResults.last().changes.single().file)
        assertTrue("new TranslatableComponent" in Files.readString(other))
        val applied = Pipeline(passes).run(root)
        assertEquals(dry.passResults, applied.passResults)
        assertTrue("Component.Serializer.toJson(Component.translatable(" in Files.readString(other))
    }
}
