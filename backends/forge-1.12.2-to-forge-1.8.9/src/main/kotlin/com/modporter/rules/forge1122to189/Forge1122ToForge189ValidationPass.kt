package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.ReportNote
import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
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
        RULE_MOD_METADATA_CONTRACT,
    )

    companion object {
        const val RULE_RESIDUAL_1122_IMPORT = "forge1122-189.validation.residual-1122-import"
        const val RULE_BUILD_CONTRACT = "forge1122-189.validation.build-contract"
        const val RULE_MOD_METADATA_CONTRACT = "forge1122-189.validation.mod-metadata-contract"

        private val TEMPLATE_TOKEN_RE = Regex("""(@[^@\s]+@|\$\{[^}]+\}|%[^%\s]+%)""")
        private val VALID_MODID_RE = Regex("""^[A-Za-z0-9_.-]+$""")
        private val BUILD_REPLACE_TOKEN_RE = Regex("""\b(?:replace|replaceToken)\s*\(?\s*['"]([^'"]+)['"]\s*,""")
        private val MCMOD_MODID_RE = Regex(""""modid"\s*:\s*"([^"]+)"""")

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
            "net.minecraftforge.common.config.ConfigManager",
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
    override fun finishProject(projectDir: Path) = sdkContext.clearStagingFor(projectDir)

    private fun run(project: Path, apply: Boolean): PassResult {
        val staging = sdkContext.stagingFor(project)
        val refusals = mutableListOf<RuleRefusal>()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8),
        )

        val parsedUnits = linkedMapOf<Path, CompilationUnit>()
        for (file in Forge1122BackportJavaLayout.javaFiles(project, includeTests = false)) {
            val text = staging.readUtf8(file)
            val cu = parser.parse(text).result.orElse(null) ?: continue
            parsedUnits[file] = cu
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

            val sourceIndex = sdkContext.sourceIndex
            val targetIndex = sdkContext.targetIndex
            fun isAbsentTargetSdkType(name: String): Boolean {
                if (sourceIndex == null || targetIndex == null) return false
                if (!name.startsWith("net.minecraft.") && !name.startsWith("net.minecraftforge.")) return false
                val srcBin = sourceIndex.resolveBinaryName(name) ?: return false
                return targetIndex.resolveBinaryName(name) == null && !targetIndex.has(srcBin)
            }

            fun checkName(raw: String, line: Int) {
                if (isForbidden1122Type(raw) || isAbsentTargetSdkType(raw)) {
                    flag(line, raw)
                    return
                }
                if ('.' in raw) {
                    val head = raw.substringBefore('.')
                    val tail = raw.substringAfter('.')
                    explicitImps[head]?.let {
                        val combined = "$it.$tail"
                        if (isForbidden1122Type(combined) || isAbsentTargetSdkType(combined)) flag(line, combined)
                    }
                    for (pkg in wildcardPkgs) {
                        val combined = "$pkg.$raw"
                        if (isForbidden1122Type(combined) || isAbsentTargetSdkType(combined)) flag(line, combined)
                    }
                } else {
                    for (pkg in wildcardPkgs) {
                        val combined = "$pkg.$raw"
                        if (isForbidden1122Type(combined) || isAbsentTargetSdkType(combined)) flag(line, combined)
                    }
                }
            }

            // 1. Imports
            for (imp in cu.imports) {
                val line = imp.begin.map { it.line }.orElse(1)
                val name = imp.nameAsString
                val checkTarget = if (imp.isStatic && !imp.isAsterisk) name.substringBeforeLast('.', name) else name
                if (isForbidden1122Type(checkTarget, isWildcardPkg = imp.isAsterisk) ||
                    (!imp.isAsterisk && isAbsentTargetSdkType(checkTarget))
                ) {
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
                    checkName(full, line)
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

        // Validate @Mod(modid) template-token expansion & mcmod.info consistency across staged sources.
        if (!staging.blocked) {
            validateModMetadataContract(project, staging, parsedUnits, refusals)
        }

        if (refusals.isNotEmpty()) {
            staging.markBlocked()
        }

        // Publish only after all four passes agree. Always retire the analysis, including on rollback.
        val retained = try {
            if (apply && !staging.blocked) staging.flushToDisk() else 0
        } finally {
            sdkContext.clearStagingFor(project)
        }
        val notes = if (retained == 0) emptyList() else listOf(
            ReportNote("Cleanup warning", "Project committed. $retained temporary file(s) retained. See the private log.")
        )
        return PassResult(name, emptyList(), notes = notes, refusals = refusals, registeredRuleIds = registeredRuleIds)
    }

    private fun validateModMetadataContract(
        project: Path,
        staging: Forge1122BackportSdkContext.CrossPassStaging,
        parsedUnits: Map<Path, CompilationUnit>,
        refusals: MutableList<RuleRefusal>,
    ) {
        val stringConsts = hashMapOf<Pair<String?, String>, String>()
        for (cu in parsedUnits.values) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsName = cls.nameAsString
                for (fd in cls.fields) {
                    val isConst = (fd.isStatic && fd.isFinal) || cls.isInterface
                    if (!isConst || fd.elementType.asString() != "String") continue
                    for (v in fd.variables) {
                        val lit = v.initializer.orElse(null) as? StringLiteralExpr ?: continue
                        val value = lit.asString()
                        stringConsts[clsName to v.nameAsString] = value
                        stringConsts.putIfAbsent(null to v.nameAsString, value)
                    }
                }
            }
        }

        val buildFile = project.resolve("build.gradle")
        val configuredBuildTokens = hashSetOf<String>()
        if (staging.exists(buildFile)) {
            val uncommentedBuild = SourceMask.mask(staging.readUtf8(buildFile), literals = false)
            for (m in BUILD_REPLACE_TOKEN_RE.findAll(uncommentedBuild)) {
                configuredBuildTokens += m.groupValues[1]
            }
        }

        val concreteMcmodIds = linkedSetOf<String>()
        for (resRoot in Forge1122BackportJavaLayout.resourceRoots(project)) {
            val mcmod = resRoot.resolve("mcmod.info")
            if (!staging.exists(mcmod)) continue
            val content = staging.readUtf8(mcmod)
            for (m in MCMOD_MODID_RE.findAll(content)) {
                val id = m.groupValues[1].trim()
                if (id.isNotEmpty() && !TEMPLATE_TOKEN_RE.containsMatchIn(id)) {
                    concreteMcmodIds += id
                }
            }
        }

        for ((file, cu) in parsedUnits) {
            val rel = project.relativize(file)
            for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                val annName = ann.nameAsString
                if (annName != "Mod" && annName != "net.minecraftforge.fml.common.Mod") continue
                val modidExpr = ann.pairs.firstOrNull { it.nameAsString == "modid" }?.value ?: continue
                val line = ann.begin.map { it.line }.orElse(1)
                val enclCls = ann.findAncestor(ClassOrInterfaceDeclaration::class.java).map { it.nameAsString }.orElse(null)
                val resolvedModId: String? = when (modidExpr) {
                    is StringLiteralExpr -> modidExpr.asString()
                    is NameExpr -> stringConsts[enclCls to modidExpr.nameAsString] ?: stringConsts[null to modidExpr.nameAsString]
                    is FieldAccessExpr -> {
                        val ownerSimple = modidExpr.scope.toString().substringAfterLast('.')
                        stringConsts[ownerSimple to modidExpr.nameAsString] ?: stringConsts[null to modidExpr.nameAsString]
                    }
                    else -> null
                }
                if (resolvedModId == null) continue

                val placeholders = TEMPLATE_TOKEN_RE.findAll(resolvedModId).map { it.value }.toList()
                if (placeholders.isNotEmpty()) {
                    val missingTokens = placeholders.filter { it !in configuredBuildTokens }
                    if (missingTokens.isNotEmpty()) {
                        refusals += Forge1122BackportNameResolution.refusal(
                            RULE_MOD_METADATA_CONTRACT,
                            rel,
                            line,
                            RefusalCategory.UNSUPPORTED_LOADER_API,
                            "Unexpanded template token(s) ${missingTokens.joinToString(", ")} in @Mod(modid = \"$resolvedModId\") have no matching case-sensitive source replacement in build.gradle",
                        )
                    }
                    continue
                }

                if (!VALID_MODID_RE.matches(resolvedModId)) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_MOD_METADATA_CONTRACT,
                        rel,
                        line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "Invalid @Mod(modid = \"$resolvedModId\") contains characters unsupported by Forge 1.8.9 mod metadata",
                    )
                    continue
                }

                if (concreteMcmodIds.isNotEmpty() && concreteMcmodIds.none { it.equals(resolvedModId, ignoreCase = true) }) {
                    refusals += Forge1122BackportNameResolution.refusal(
                        RULE_MOD_METADATA_CONTRACT,
                        rel,
                        line,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "@Mod(modid = \"$resolvedModId\") conflicts with mcmod.info modid(s): ${concreteMcmodIds.joinToString(", ")}",
                    )
                }
            }
        }
    }
}
