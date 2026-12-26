package com.modporter.rules.forge1122to189

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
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
 * Scans BOTH imports AND AST nodes (`ClassOrInterfaceType`, `AnnotationExpr`,
 * `FieldAccessExpr`, `NameExpr`) so residual FQN or wildcard-imported 1.12.2 APIs
 * never slip past validation, and checks the rewritten `build.gradle` contract.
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

        private val FORBIDDEN_1122_PREFIXES = listOf(
            "net.minecraft.util.math.",
            "net.minecraft.util.text.",
            "net.minecraft.advancements.",
            "net.minecraft.world.storage.loot.",
            "net.minecraft.network.datasync.",
            "net.minecraftforge.client.settings.",
            "net.minecraftforge.event.RegistryEvent.",
            "net.minecraftforge.client.event.ModelRegistryEvent.",
            "net.minecraftforge.fml.common.Mod.EventBusSubscriber.",
            "net.minecraftforge.energy.",
            "net.minecraftforge.fluids.capability.CapabilityFluidHandler.",
            "net.minecraftforge.fluids.capability.IFluidHandler.",
            "net.minecraftforge.common.config.Config.",
        )

        private val FORBIDDEN_1122_EXACT_TYPES = setOf(
            "net.minecraft.util.EnumHand",
            "net.minecraft.util.EnumActionResult",
            "net.minecraft.util.ActionResult",
            "net.minecraft.util.NonNullList",
            "net.minecraft.util.SoundEvent",
            "net.minecraft.util.SoundCategory",
            "net.minecraft.init.SoundEvents",
            "net.minecraft.init.Biomes",
            "net.minecraft.init.MobEffects",
            "net.minecraft.init.Enchantments",
            "net.minecraft.block.SoundType",
            "net.minecraft.world.gen.IChunkGenerator",
            "net.minecraft.inventory.EntityEquipmentSlot",
            "net.minecraftforge.fml.common.registry.ForgeRegistries",
            "net.minecraftforge.event.RegistryEvent",
            "net.minecraftforge.client.event.ModelRegistryEvent",
            "net.minecraftforge.fml.common.Mod.EventBusSubscriber",
            "net.minecraftforge.fluids.capability.CapabilityFluidHandler",
            "net.minecraftforge.fluids.capability.IFluidHandler",
            "net.minecraftforge.common.config.Config",
            "net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickBlock",
            "net.minecraftforge.event.entity.player.PlayerInteractEvent.LeftClickBlock",
            "net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickItem",
            "net.minecraftforge.event.entity.player.PlayerInteractEvent.LeftClickEmpty",
            "net.minecraftforge.event.entity.player.PlayerInteractEvent.RightClickEmpty",
            "net.minecraftforge.event.entity.player.PlayerInteractEvent.EntityInteract",
            "net.minecraftforge.event.entity.player.PlayerInteractEvent.EntityInteractSpecific",
            "net.minecraftforge.fml.relauncher.IFMLLoadingPlugin",
            "net.minecraft.launchwrapper.IClassTransformer",
        ) + Forge1122BackportMappings.REMOVED_VANILLA_TYPES

        private fun isForbidden1122Type(name: String, isWildcardPkg: Boolean = false): Boolean {
            if (name in FORBIDDEN_1122_EXACT_TYPES) return true
            return FORBIDDEN_1122_PREFIXES.any { pref ->
                name == pref || name.startsWith(pref) || (isWildcardPkg && "$name." == pref)
            }
        }
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val staging = sdkContext.stagingFor(project)
        val refusals = mutableListOf<RuleRefusal>()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8),
        )

        for (file in Forge1122BackportJavaLayout.javaFiles(project, includeTests = false)) {
            val text = staging.readUtf8(file)
            val cu = parser.parse(text).result.orElse(null) ?: continue
            val rel = project.relativize(file)
            val seen = hashSetOf<Pair<Int, String>>()

            fun flag(line: Int, symbol: String) {
                if (seen.add(line to symbol)) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_RESIDUAL_1122_IMPORT,
                        rel,
                        line,
                        RefusalCategory.MISSING_TARGET_SDK,
                        "Residual Forge 1.12.2-only API reference '$symbol' remained after migration",
                    )
                }
            }

            val wildcardPkgs = cu.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }.toSet()
            val explicitImps = cu.imports.filter { !it.isStatic && !it.isAsterisk }
                .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }

            fun checkName(raw: String, line: Int) {
                if (isForbidden1122Type(raw)) {
                    flag(line, raw)
                    return
                }
                if ('.' in raw) {
                    val head = raw.substringBefore('.')
                    val tail = raw.substringAfter('.')
                    explicitImps[head]?.let { if (isForbidden1122Type("$it.$tail")) flag(line, "$it.$tail") }
                    for (pkg in wildcardPkgs) {
                        if (isForbidden1122Type("$pkg.$raw")) flag(line, "$pkg.$raw")
                    }
                } else {
                    for (pkg in wildcardPkgs) {
                        if (isForbidden1122Type("$pkg.$raw")) flag(line, "$pkg.$raw")
                    }
                }
            }

            // 1. Imports
            for (imp in cu.imports) {
                val line = imp.begin.map { it.line }.orElse(1)
                val name = imp.nameAsString
                val checkTarget = if (imp.isStatic && !imp.isAsterisk) name.substringBeforeLast('.', name) else name
                if (isForbidden1122Type(checkTarget, isWildcardPkg = imp.isAsterisk)) {
                    flag(line, name)
                }
            }

            // 2. AST ClassOrInterfaceType (catches FQN and wildcard-imported residual 1.12.2 types, including generic type args)
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                val pt = t.parentNode.orElse(null) as? ClassOrInterfaceType
                if (pt != null && pt.scope.orElse(null) === t) continue
                checkName(t.nameWithScope, t.begin.map { it.line }.orElse(1))
            }

            // 3. AST AnnotationExpr
            for (a in cu.findAll(AnnotationExpr::class.java)) {
                checkName(a.nameAsString, a.begin.map { it.line }.orElse(1))
            }

            // 4. AST FieldAccessExpr (catches FQN and wildcard static references like `SoundEvents.X` or `net.minecraft.init.Biomes.PLAINS`)
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val line = fa.begin.map { it.line }.orElse(1)
                val full = fa.toString()
                if (full.startsWith("net.minecraft.") || full.startsWith("net.minecraftforge.")) {
                    checkName(full, line)
                    checkName(fa.scope.toString(), line)
                } else if (fa.scope is NameExpr && !Forge1122BackportNameResolution.isLocalParameterOrField(fa, (fa.scope as NameExpr).nameAsString)) {
                    checkName((fa.scope as NameExpr).nameAsString, line)
                }
            }
        }

        // Validate staged build.gradle contract in BOTH analyze() and apply() when Pass 1 was not already refused.
        val buildFile = project.resolve("build.gradle")
        if (!staging.blocked && staging.exists(buildFile)) {
            val raw = staging.readUtf8(buildFile)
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

        if (refusals.isNotEmpty()) {
            staging.markBlocked()
        }

        // Single atomic commit point across all 4 passes: flush strictly when apply=true AND zero prior/current refusals.
        if (apply && !staging.blocked && refusals.isEmpty()) {
            staging.flushToDisk()
        }
        sdkContext.clearStagingFor(project)

        return PassResult(name, emptyList(), refusals = refusals, registeredRuleIds = registeredRuleIds)
    }
}
