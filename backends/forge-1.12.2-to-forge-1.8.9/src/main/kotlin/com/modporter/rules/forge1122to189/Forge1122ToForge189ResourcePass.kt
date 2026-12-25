package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.streams.toList

/**
 * Migrates Forge 1.12.2 resources and metadata to Forge 1.8.9 (`pack_format` 2, `mcmod.info`,
 * `en_us.lang` -> `en_US.lang`, Access Transformer class relocation), and explicitly refuses
 * 1.12.2-only data-driven JSON systems (advancements, loot tables, JSON recipes) that 1.8.9
 * does not load automatically. Buffers all edits and mutates disk only when `refusals.isEmpty()`.
 */
internal class Forge1122ToForge189ResourcePass(
    private val sdkContext: Forge1122BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 -> 1.8.9 Resource & Metadata Migration"
    override val order = 20
    override val registeredRuleIds = setOf(
        RULE_MCMOD_INFO,
        RULE_PACK_MCMETA,
        RULE_LANG_CASE,
        RULE_AT_RELOCATE,
        RULE_REFUSE_ADVANCEMENTS,
        RULE_REFUSE_LOOT_TABLES,
        RULE_REFUSE_JSON_RECIPES,
    )

    companion object {
        const val RULE_MCMOD_INFO = "forge1122-189.resource.mcmod-info"
        const val RULE_PACK_MCMETA = "forge1122-189.resource.pack-mcmeta"
        const val RULE_LANG_CASE = "forge1122-189.resource.lang-case"
        const val RULE_AT_RELOCATE = "forge1122-189.resource.at-relocate"
        const val RULE_REFUSE_ADVANCEMENTS = "forge1122-189.resource.advancements-refusal"
        const val RULE_REFUSE_LOOT_TABLES = "forge1122-189.resource.loot-tables-refusal"
        const val RULE_REFUSE_JSON_RECIPES = "forge1122-189.resource.json-recipes-refusal"

        private val LANG_FILE_RE = Regex("""^([a-z]{2,3})_([a-z]{2})\.lang$""")
        private val AT_CLASS_RE = Regex("""(?m)^([ \t]*(?:public|protected|private|default)(?:[+-]f)?[ \t]+)([a-zA-Z0-9_.$]+)""")
    }

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val pendingWrites = linkedMapOf<Path, String>()
        val pendingMoves = mutableListOf<Pair<Path, Path>>()
        val roots = Forge1122BackportJavaLayout.resourceRoots(project)
        val classRenames = sdkContext.mappings.classRenames

        for (root in roots) {
            // 1. mcmod.info (mcversion, acceptedMinecraftVersions, and case-sensitive Forge 1.8.9 modid "Forge" vs 1.12.2 "forge")
            val mcmod = root.resolve("mcmod.info")
            if (Files.isRegularFile(mcmod)) {
                val before = Forge1122BackportJavaLayout.readUtf8(mcmod)
                val after = Regex("""("mcversion"\s*:\s*")1\.12(?:\.2)?(")""")
                    .replace(before) { m -> "${m.groupValues[1]}1.8.9${m.groupValues[2]}" }
                    .let { s ->
                        Regex("""("acceptedMinecraftVersions"\s*:\s*")[^"]*1\.12[^"]*(")""")
                            .replace(s) { m -> "${m.groupValues[1]}[1.8.9]${m.groupValues[2]}" }
                    }
                    .let { s ->
                        Regex("""("(?:requiredMods|dependencies)"\s*:\s*\[(?:[^"\\]|"(?:\\.|[^"\\])*")*?\])""")
                            .replace(s) { arrMatch ->
                                Regex(""""forge(?:@[^"]*)?"""").replace(arrMatch.value) { m ->
                                    m.value.replaceFirst("\"forge", "\"Forge")
                                        .replace(Regex("""14\.(?:21|22|23)\.\d+\.\d+"""), "11.15.1.2318")
                                }
                            }
                    }
                if (after != before) {
                    changes += Change(
                        project.relativize(mcmod), 1,
                        "Update mcmod.info mcversion and case-sensitive Forge modid for Forge 1.8.9",
                        "1.12.2/forge", "1.8.9/Forge", Confidence.HIGH, RULE_MCMOD_INFO,
                    )
                    pendingWrites[mcmod] = after
                }
            }

            // 2. pack.mcmeta: pack_format 3 -> 2
            val mcmeta = root.resolve("pack.mcmeta")
            if (Files.isRegularFile(mcmeta)) {
                val before = Forge1122BackportJavaLayout.readUtf8(mcmeta)
                val after = Regex("""("pack_format"\s*:\s*)3\b""")
                    .replace(before) { m -> "${m.groupValues[1]}2" }
                if (after != before) {
                    changes += Change(
                        project.relativize(mcmeta), 1,
                        "Update pack.mcmeta pack_format from 3 to 2 for Forge 1.8.9",
                        "3", "2", Confidence.HIGH, RULE_PACK_MCMETA,
                    )
                    pendingWrites[mcmeta] = after
                }
            }

            // 3. Assets scan: lang file casing + fail-closed refusals for 1.12.2-only JSON systems
            val assetsDir = root.resolve("assets")
            if (Files.isDirectory(assetsDir)) {
                val files = Files.walk(assetsDir).use { s ->
                    s.filter { Files.isRegularFile(it) }.sorted().toList()
                }
                for (file in files) {
                    val relAssets = assetsDir.relativize(file).toString().replace('\\', '/')
                    val relProject = project.relativize(file)
                    val parts = relAssets.split('/')
                    if (parts.size >= 3) {
                        when (parts[1]) {
                            "advancements" -> if (relAssets.endsWith(".json")) {
                                refusals += Forge1122BackportNameResolution.refusal(
                                    RULE_REFUSE_ADVANCEMENTS, relProject, 1,
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    "1.12.2 JSON advancement '$relAssets' has no automatic loader in Forge 1.8.9",
                                )
                            }
                            "loot_tables" -> if (relAssets.endsWith(".json")) {
                                refusals += Forge1122BackportNameResolution.refusal(
                                    RULE_REFUSE_LOOT_TABLES, relProject, 1,
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    "1.12.2 JSON loot table '$relAssets' has no automatic loader in Forge 1.8.9",
                                )
                            }
                            "recipes" -> if (relAssets.endsWith(".json")) {
                                refusals += Forge1122BackportNameResolution.refusal(
                                    RULE_REFUSE_JSON_RECIPES, relProject, 1,
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    "1.12.2 JSON recipe '$relAssets' has no automatic loader in Forge 1.8.9",
                                )
                            }
                            "lang" -> {
                                val fileName = file.fileName.toString()
                                val match = LANG_FILE_RE.matchEntire(fileName)
                                if (match != null) {
                                    val targetName = "${match.groupValues[1]}_${match.groupValues[2].uppercase()}.lang"
                                    val targetFile = file.parent.resolve(targetName)
                                    if (targetName != fileName && !Files.exists(targetFile)) {
                                        changes += Change(
                                            relProject, 1,
                                            "Rename 1.12.2 lowercase lang file to 1.8.9 pack_format 2 region casing ($targetName)",
                                            fileName, targetName, Confidence.HIGH, RULE_LANG_CASE,
                                        )
                                        pendingMoves += file to targetFile
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Relocate class names in Access Transformer configs (*_at.cfg and accesstransformer.cfg)
            val atDirs = listOf(root, root.resolve("META-INF")).filter { Files.isDirectory(it) }
            for (atDir in atDirs) {
                Files.list(atDir).use { stream ->
                    stream.filter {
                        Files.isRegularFile(it) && (it.fileName.toString().endsWith("_at.cfg") ||
                            it.fileName.toString() == "accesstransformer.cfg")
                    }
                        .sorted()
                        .toList()
                }.forEach { atFile ->
                    val before = Forge1122BackportJavaLayout.readUtf8(atFile)
                    val after = AT_CLASS_RE.replace(before) { m ->
                        val cls = m.groupValues[2]
                        val mapped = classRenames[cls] ?: cls
                        m.groupValues[1] + mapped
                    }
                    if (after != before) {
                        changes += Change(
                            project.relativize(atFile), 1,
                            "Relocate 1.12.2 class names in Access Transformer to 1.8.9",
                            "1.12.2 AT classes", "1.8.9 AT classes", Confidence.HIGH, RULE_AT_RELOCATE,
                        )
                        pendingWrites[atFile] = after
                    }
                }
            }
        }

        // Strict atomic discipline: NEVER mutate or move files when any refusal was recorded.
        if (apply && refusals.isEmpty()) {
            for ((path, content) in pendingWrites) {
                Files.writeString(path, content, UTF_8)
            }
            for ((src, dst) in pendingMoves) {
                val tmp = Files.createTempFile(src.parent, "modporter-lang-", ".tmp")
                Files.move(src, tmp, StandardCopyOption.REPLACE_EXISTING)
                Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING)
            }
        }

        return PassResult(
            name,
            if (refusals.isEmpty()) changes else emptyList(),
            refusals = refusals,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
