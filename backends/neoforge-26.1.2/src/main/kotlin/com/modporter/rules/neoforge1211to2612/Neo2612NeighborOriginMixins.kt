package com.modporter.rules.neoforge1211to2612

import java.nio.file.Path

/** Pinned 26.1.2 sender descriptors and queue sites for Create's legacy source-position bridge. */
internal object Neo2612NeighborOriginMixins {
    private const val WORLD = "net.minecraft.world.level"
    private const val UPDATER = "$WORLD.redstone.CollectingNeighborUpdater"
    private const val UPDATER_SHA = "37724f498991e08c9b3e2cf641cb8acf1722cd1afe86ca74d2c79675a49fae81"
    private const val LEVEL = "Lnet/minecraft/world/level/Level;"
    private const val SERVER = "Lnet/minecraft/server/level/ServerLevel;"
    private const val POS = "Lnet/minecraft/core/BlockPos;"
    private const val BLOCK = "Lnet/minecraft/world/level/block/Block;"
    private const val STATE = "Lnet/minecraft/world/level/block/state/BlockState;"
    private const val ORIENTATION = "Lnet/minecraft/world/level/redstone/Orientation;"
    private const val EXECUTE = "Lnet/minecraft/world/level/redstone/NeighborUpdater;executeUpdate($LEVEL$STATE$POS$BLOCK${ORIENTATION}Z)V"
    private const val ARG_ORIGIN = "@Local(argsOnly = true) BlockPos origin"

    private data class Site(
        val method: String,
        val full: Boolean = false,
        val static: Boolean = false,
        val server: Boolean = false,
        val origin: String = "target",
        val local: String? = null
    )

    fun template(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }

    fun register(project: Path, helper: String, mixins: Neo2612GeneratedMixins) {
        fun register(name: String, src: String, target: String, sha: String, sourceOwner: String = target) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name, src.replace("@HELPER@", helper), target, sourceOwner.replace('.', '/') + ".java", sha,
                family = "Create legacy neighbor origins"
            ))
        }

        register("LegacyNeighborCaptureMixin", template("LegacyNeighborCaptureMixin"), UPDATER, UPDATER_SHA)
        for (record in listOf("Simple", "Full", "Multi")) {
            val target = "$UPDATER${'$'}${record}NeighborUpdate"
            val name = "Legacy${record}NeighborDispatchMixin"
            val multi = record == "Multi"
            val storage = if (multi) {
                "    @Shadow @org.spongepowered.asm.mixin.Final private BlockPos sourcePos;"
            } else """
                |    @Shadow public abstract Block block();
                |    @org.spongepowered.asm.mixin.Unique private @Nullable BlockPos modporterOrigin;
                |
                |    @Override
                |    public void modporter${'$'}captureOrigin(Level level, BlockPos target) {
                |        this.modporterOrigin = LegacyNeighborOrigins.capture(level, target, this.block());
                |    }
            """.trimMargin()
            val src = template("LegacyNeighborDispatchMixin")
                .replace("@NAME@", name)
                .replace("@TARGET@", target)
                .replace("@IMPLEMENTS@", if (multi) "" else " implements LegacyNeighborOrigins.QueuedNotice")
                .replace("@STORAGE@", storage)
                .replace("@EXECUTE@", EXECUTE)
                .replace("@ORIGIN@", if (multi) "this.sourcePos" else "this.modporterOrigin")
            register(name, src, target, UPDATER_SHA, UPDATER)
        }

        fun sender(owner: String, sha: String, vararg sites: Site) {
            val target = "$WORLD.$owner"
            val name = "Legacy${owner.substringAfterLast('.')}NeighborSenderMixin"
            val src = template("LegacyNeighborSenderMixin").replace("@TARGET@", target).replace("@NAME@", name)
                .replace("@HANDLERS@", sites.mapIndexed(::handler).joinToString("\n\n"))
            register(name, src, target, sha)
        }
        sender("block.IceBlock", "b5093c8c232464a458ee66bf62c7bc8aa3f3ac6ac165e2a0aae521929ed01c08",
            Site("melt($STATE$LEVEL$POS)V"))
        sender("block.BaseRailBlock", "21681c296073729c71779a6b2b493124e5f50dfc6d746fcac7d396f229b1b4e9",
            Site("updateState($STATE$LEVEL${POS}Z)$STATE", full = true))
        sender("block.CactusBlock", "ece7c00d2f7db95f4ce485371f4e09130b6a664a46ebd0d1d510a4823c0c3a94",
            Site("randomTick($STATE$SERVER${POS}Lnet/minecraft/util/RandomSource;)V",
                full = true, server = true, origin = "origin", local = ARG_ORIGIN))
        sender("block.ObserverBlock", "35dc096752cc7996e282fc5dd00c8499b474898513e400a56265032cb23df9dc",
            Site("updateNeighborsInFront($LEVEL$POS$STATE)V", origin = "origin", local = ARG_ORIGIN))
        sender("block.DiodeBlock", "8a3549cfe63e4cbc3bf47fe7626ff3c0ee38cd6ce2b7b52c4554419e3f5360ec",
            Site("updateNeighborsInFront($LEVEL$POS$STATE)V", origin = "origin", local = ARG_ORIGIN))
        sender("block.DetectorRailBlock", "99c1b1737adc8fb39d1b8c9a43cf574c85a27a75615b171897ec51639001736e",
            Site("updatePowerToConnected($LEVEL$POS${STATE}Z)V", full = true, origin = "origin", local = ARG_ORIGIN))
        sender("block.piston.PistonMovingBlockEntity", "f402eaabd47e287741b775dd3fb68717e11e06609959f4843a00df59f596489a",
            Site("finalTick()V"),
            Site("tick($LEVEL$POS${STATE}Lnet/minecraft/world/level/block/piston/PistonMovingBlockEntity;)V", static = true))
        sender("block.piston.PistonHeadBlock", "cf6aead9f0dac10752289c736477457f86e5d7d7982a7a0312ae0a27b53b6ce2",
            Site("neighborChanged($STATE$LEVEL$POS$BLOCK${ORIENTATION}Z)V",
                origin = "LegacyNeighborOrigins.origin(level, head, block)", local = "@Local(argsOnly = true) BlockPos head"))
        sender("redstone.ExperimentalRedstoneWireEvaluator", "8557818229523402e31ea9133fabc2038f8787c5e7d5a548b8bf940f273acdf5",
            Site("lambda\$causeNeighborUpdates\$0($LEVEL${POS}I)V", full = true, origin = "origin", local = ARG_ORIGIN),
            Site("lambda\$causeNeighborUpdates\$0($LEVEL${POS}I)V", origin = "origin", local = "@Local(index = 8) BlockPos origin"))
        sender("Level", "24898ea2e42578785d981239525ac7bc0a6f765c075eae2a1350e32ae58b0cfe",
            Site("updateNeighbourForOutputSignal($POS$BLOCK)V", full = true, origin = "origin", local = ARG_ORIGIN))
    }

    private fun handler(index: Int, site: Site): String {
        val receiver = if (site.server) SERVER else LEVEL
        val levelType = receiver.removePrefix("L").removeSuffix(";").replace('/', '.')
        val invoke = if (site.full) "$STATE$POS$BLOCK${ORIENTATION}Z" else "$POS$BLOCK$ORIENTATION"
        val state = if (site.full) "net.minecraft.world.level.block.state.BlockState state, " else ""
        val moved = if (site.full) ", boolean movedByPiston" else ""
        val static = if (site.static) "static " else ""
        val local = site.local?.let { ", $it" }.orEmpty()
        val args = if (site.full) "level, state, target, block, orientation, movedByPiston" else "level, target, block, orientation"
        return """
            |    @WrapOperation(method = "${site.method}",
            |            at = @At(value = "INVOKE", target = "${receiver}neighborChanged($invoke)V"), require = 1)
            |    private ${static}void modporter${'$'}send$index($levelType level, ${state}BlockPos target, Block block,
            |            @Nullable Orientation orientation$moved, Operation<Void> original$local) {
            |        LegacyNeighborOrigins.withOrigin(level, target, block, ${site.origin}, () -> original.call($args));
            |    }
        """.trimMargin()
    }
}
