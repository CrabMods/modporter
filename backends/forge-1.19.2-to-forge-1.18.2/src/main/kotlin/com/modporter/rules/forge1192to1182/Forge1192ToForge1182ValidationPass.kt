package com.modporter.rules.forge1192to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Validates that no Forge 1.19.2-only APIs or unported 1.19 content classes survive migration.
 */
internal class Forge1192ToForge1182ValidationPass(
    @Suppress("unused") private val sdkContext: Forge1192BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 -> 1.18.2 validation & removed-API check"
    override val order = 40
    override val registeredRuleIds = setOf(RULE_REMOVED_1192_API_CHECK)

    companion object {
        const val RULE_REMOVED_1192_API_CHECK = "forge1192-1182.removed-1192-api-check"

        private val FORBIDDEN_1192_IMPORTS = setOf(
            "net.minecraft.util.RandomSource",
            "net.minecraft.network.chat.contents.LiteralContents",
            "net.minecraft.network.chat.contents.TranslatableContents",
            "net.minecraft.network.chat.contents.KeybindContents",
            "net.minecraft.network.chat.contents.SelectorContents",
            "net.minecraft.network.chat.contents.ScoreContents",
            "net.minecraft.network.chat.contents.NbtContents",
            "net.minecraft.network.chat.contents.TranslatableFormatException",
            "net.minecraft.network.chat.PlayerChatMessage",
            "net.minecraft.network.chat.MessageSignature",
            "net.minecraft.network.chat.SignedMessageChain",
            "net.minecraft.network.chat.LastSeenMessages",
            "net.minecraft.world.entity.player.ProfilePublicKey",
            "net.minecraft.world.entity.monster.warden.Warden",
            "net.minecraft.world.entity.animal.allay.Allay",
            "net.minecraft.world.entity.animal.frog.Frog",
            "net.minecraft.world.entity.animal.frog.Tadpole",
            "net.minecraft.world.level.block.SculkCatalystBlock",
            "net.minecraft.world.level.block.SculkShriekerBlock",
            "net.minecraft.world.level.block.SculkBlock",
            "net.minecraft.world.level.block.SculkBehaviour",
            "net.minecraft.world.level.block.SculkSpreader",
            "net.minecraft.world.level.block.MangrovePropaguleBlock",
            "net.minecraft.world.level.block.MudBlock",
            "net.minecraft.world.item.InstrumentItem",
            "net.minecraft.world.entity.vehicle.ChestBoat",
            "net.minecraft.world.entity.AnimationState",
            "net.minecraftforge.registries.RegisterEvent",
            "net.minecraftforge.registries.MissingMappingsEvent",
            "net.minecraftforge.common.capabilities.ForgeCapabilities",
            "net.minecraftforge.fluids.FluidType",
            "net.minecraftforge.client.ChunkRenderTypeSet",
            "net.minecraftforge.client.model.data.ModelData",
            "net.minecraftforge.client.model.IQuadTransformer",
            "net.minecraftforge.client.model.QuadTransformers",
            "net.minecraftforge.client.extensions.common.IClientItemExtensions",
            "net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions",
            "net.minecraftforge.client.event.RegisterClientTooltipComponentFactoriesEvent",
            "net.minecraftforge.client.event.RegisterGuiOverlaysEvent",
            "net.minecraftforge.client.gui.overlay.VanillaGuiOverlay",
            "net.minecraft.commands.synchronization.ArgumentTypeInfo",
            "net.minecraft.commands.synchronization.ArgumentTypeInfos",
            "net.minecraft.commands.synchronization.SingletonArgumentInfo",
            "net.minecraft.commands.CommandBuildContext",
            "net.minecraftforge.client.extensions.common.IClientBlockExtensions",
            "net.minecraftforge.client.event.RegisterKeyMappingsEvent",
            "net.minecraftforge.event.entity.EntityJoinLevelEvent",
            "net.minecraftforge.event.entity.EntityLeaveLevelEvent",
            "net.minecraftforge.event.level.LevelEvent",
            "net.minecraftforge.event.level.BlockEvent",
            "net.minecraftforge.event.level.ChunkEvent",
            "net.minecraftforge.event.level.ChunkTicketLevelUpdatedEvent",
            "net.minecraftforge.data.event.GatherDataEvent",
            "net.minecraftforge.client.event.RegisterColorHandlersEvent",
            "net.minecraftforge.client.event.RegisterParticleProvidersEvent",
        )

        private val FORBIDDEN_1192_PACKAGE_PREFIXES = listOf(
            "net.minecraft.world.entity.monster.warden.",
            "net.minecraft.world.entity.animal.allay.",
            "net.minecraft.world.entity.animal.frog.",
            "net.minecraft.network.chat.contents.",
            "net.minecraft.client.animation.",
            "net.minecraftforge.common.world.BiomeModifier",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir)
    override fun apply(projectDir: Path) = run(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path): PassResult {
        val errors = mutableListOf<String>()
        val accepted = mutableListOf<String>()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17),
        )
        var anyForbidden = false
        for (file in Forge1192BackportJavaLayout.javaFiles(project, includeTests = false)) {
            val text = Forge1192BackportJavaLayout.readUtf8(file)
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.problems.isNotEmpty() || parsed.result.isEmpty) {
                errors += "Invalid migrated Java source: ${project.relativize(file)}"
                anyForbidden = true
                continue
            }
            val cu = parsed.result.get()
            for (imp in cu.imports) {
                val name = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (name in FORBIDDEN_1192_IMPORTS || FORBIDDEN_1192_PACKAGE_PREFIXES.any { name.startsWith(it) }) {
                    anyForbidden = true
                    errors += "Remaining 1.19.2-only import '$name' in ${project.relativize(file)}:$line"
                }
            }
        }
        if (!anyForbidden) {
            accepted += RULE_REMOVED_1192_API_CHECK
        }
        return PassResult(name, emptyList(), errors, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }
}
