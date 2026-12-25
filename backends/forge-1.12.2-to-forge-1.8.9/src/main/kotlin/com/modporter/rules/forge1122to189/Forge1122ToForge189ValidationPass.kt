package com.modporter.rules.forge1122to189

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.platforms.SourceMask
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Post-migration fail-closed validation pass for Forge 1.12.2 -> Forge 1.8.9.
 * Verifies no residual 1.12.2-only imports survive and that `build.gradle`
 * declares ForgeGradle 2.1, Forge 1.8.9, UTF-8 javac encoding, and `reobfJar`.
 */
internal class Forge1122ToForge189ValidationPass(
    private val sdkContext: Forge1122BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 -> 1.8.9 post-migration contract validation"
    override val order = 40
    override val registeredRuleIds = setOf(
        RULE_RESIDUAL_1122_IMPORT,
        RULE_BUILD_CONTRACT,
    )

    companion object {
        const val RULE_RESIDUAL_1122_IMPORT = "forge1122-189.validation.residual-1122-import"
        const val RULE_BUILD_CONTRACT = "forge1122-189.validation.build-contract"

        private val FORBIDDEN_1122_IMPORT_PREFIXES = listOf(
            "net.minecraft.util.math.",
            "net.minecraft.util.text.",
            "net.minecraft.advancements.",
            "net.minecraft.world.storage.loot.",
            "net.minecraftforge.event.RegistryEvent",
            "net.minecraftforge.client.event.ModelRegistryEvent",
            "net.minecraftforge.energy.",
        )

        private val FORBIDDEN_1122_EXACT_IMPORTS = setOf(
            "net.minecraft.util.EnumHand",
            "net.minecraft.util.EnumActionResult",
            "net.minecraft.util.ActionResult",
            "net.minecraft.util.SoundEvent",
            "net.minecraft.util.SoundCategory",
            "net.minecraft.init.SoundEvents",
            "net.minecraft.init.Biomes",
            "net.minecraft.init.MobEffects",
            "net.minecraft.init.Enchantments",
            "net.minecraft.block.SoundType",
            "net.minecraft.world.gen.IChunkGenerator",
            "net.minecraftforge.common.config.Config",
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val refusals = mutableListOf<RuleRefusal>()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8),
        )

        for (file in Forge1122BackportJavaLayout.javaFiles(project, includeTests = false)) {
            val text = Forge1122BackportJavaLayout.readUtf8(file)
            val cu = parser.parse(text).result.orElse(null) ?: continue
            val rel = project.relativize(file)
            for (imp in cu.imports) {
                val name = imp.nameAsString
                val forbidden = name in FORBIDDEN_1122_EXACT_IMPORTS ||
                    FORBIDDEN_1122_IMPORT_PREFIXES.any { name.startsWith(it) || (imp.isAsterisk && "$name." == it) }
                if (forbidden) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_RESIDUAL_1122_IMPORT,
                        rel,
                        imp.begin.map { it.line }.orElse(1),
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Residual Forge 1.12.2-only import '$name' remained after migration",
                    )
                }
            }
        }

        // Only verify post-rewrite build.gradle contract on apply (analyze does not mutate disk)
        if (apply) {
            val buildFile = project.resolve("build.gradle")
            if (Files.isRegularFile(buildFile)) {
                val raw = Forge1122BackportJavaLayout.readUtf8(buildFile)
                val uncommented = SourceMask.mask(raw, literals = false)
                val missing = mutableListOf<String>()
                if (Forge1122ToForge189GradleBuildPass.TARGET_FORGE_GRADLE !in uncommented) {
                    missing += "ForgeGradle:${Forge1122ToForge189GradleBuildPass.TARGET_FORGE_GRADLE}"
                }
                if (Forge1122ToForge189GradleBuildPass.TARGET_FORGE_VERSION !in uncommented) {
                    missing += Forge1122ToForge189GradleBuildPass.TARGET_FORGE_VERSION
                }
                if (!Regex("""finalizedBy\s*\(\s*['"]reobfJar['"]\s*\)""").containsMatchIn(uncommented)) {
                    missing += "jar.finalizedBy('reobfJar')"
                }
                if ("options.encoding" !in uncommented) {
                    missing += "JavaCompile options.encoding = 'UTF-8'"
                }
                if (missing.isNotEmpty()) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_BUILD_CONTRACT,
                        Path.of("build.gradle"),
                        1,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Rewritten build.gradle is missing required Forge 1.8.9 build entries: ${missing.joinToString(", ")}",
                    )
                }
            }
        }

        return PassResult(name, emptyList(), refusals = refusals, registeredRuleIds = registeredRuleIds)
    }
}
