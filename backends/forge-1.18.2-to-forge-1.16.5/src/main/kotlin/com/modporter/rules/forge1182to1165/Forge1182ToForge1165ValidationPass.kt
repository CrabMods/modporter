package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.platforms.SourceMask
import java.nio.file.Path

/**
 * Final Forge 1.16.5 backport verification pass ensuring zero stale 1.18.2 Mojang-mapped
 * imports survive into the generated 1.16.5 MCP/SRG project.
 */
internal class Forge1182ToForge1165ValidationPass(
    private val sdkContext: Forge1182BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.16.5 backport validation"
    override val order = 40
    override val registeredRuleIds = setOf(RULE_VALIDATION)

    companion object {
        const val RULE_VALIDATION = "forge1182-1165.validation.fml-validation"
        private val STALE_1182_IMPORTS = listOf(
            "net.minecraft.core.BlockPos",
            "net.minecraft.world.level.Level",
            "net.minecraft.server.level.ServerLevel",
            "net.minecraft.world.level.block.entity.BlockEntity",
            "net.minecraft.world.inventory.AbstractContainerMenu",
            "net.minecraft.nbt.CompoundTag",
            "net.minecraft.network.chat.Component",
            "net.minecraftforge.registries.RegistryObject",
            "net.minecraftforge.network.NetworkHooks",
            "net.minecraftforge.server.ServerLifecycleHooks",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!sdkContext.deferFlush) sdkContext.resetRunState()
        sdkContext.bind(project)
        if (sdkContext.sdkPair == null) {
            sdkContext.discardStaged()
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        if (sdkContext.hasPriorRefusal) {
            sdkContext.discardStaged()
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val errors = mutableListOf<String>()
        val projNorm = project.toAbsolutePath().normalize()
        val filesToCheck = LinkedHashSet<Path>()
        for (file in Forge1182BackportJavaLayout.javaFiles(project, includeTests = false)) {
            filesToCheck.add(file.toAbsolutePath().normalize())
        }
        for (staged in sdkContext.stagedPaths()) {
            if (staged.toString().endsWith(".java") && staged.startsWith(projNorm)) {
                filesToCheck.add(staged)
            }
        }
        for (file in filesToCheck) {
            if (sdkContext.isDeleted(file)) continue
            val text = SourceMask.mask(sdkContext.readStagedOrDisk(file))
            for (stale in STALE_1182_IMPORTS) {
                val pat = Regex("""(?m)^\s*import\s+(?:static\s+)?${Regex.escape(stale)}(?:\.\w+)?\s*;""")
                if (pat.containsMatchIn(text)) {
                    errors += "${projNorm.relativize(file)}: unmigrated 1.18.2 Mojang import '$stale'"
                }
            }
        }
        if (errors.isNotEmpty() || sdkContext.hasPriorRefusal) {
            sdkContext.recordRefusal()
            return PassResult(name, emptyList(), errors, registeredRuleIds = registeredRuleIds)
        }
        val published = sdkContext.flushStaged(apply)
        return PassResult(name, published, acceptedMatches = listOf(RULE_VALIDATION),
            registeredRuleIds = registeredRuleIds + published.map { it.ruleId })
    }
}
