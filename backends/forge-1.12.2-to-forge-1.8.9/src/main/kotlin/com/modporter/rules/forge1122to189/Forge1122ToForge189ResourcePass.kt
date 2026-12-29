package com.modporter.rules.forge1122to189

import com.modporter.core.pipeline.ProjectFileJournal
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import java.nio.file.Files
import java.nio.file.Path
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
        private val AT_ENTRY_RE = Regex(
            """^([ \t]*(?:public|protected|private|default)(?:[+-]f)?[ \t]+)([a-zA-Z0-9_.$]+)(?:[ \t]+([^\s#]+))?([ \t]*(?:#(.*))?)$"""
        )
        private val SRG_FIELD_RE = Regex("""^field_\d+_[a-z]+$""")
        private val SRG_METHOD_RE = Regex("""^func_\d+_[a-z]+$""")
    }

    override fun analyze(projectDir: Path) = run(projectDir)
    override fun apply(projectDir: Path) = run(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path): PassResult {
        val staging = sdkContext.stagingFor(project)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val pendingWrites = linkedMapOf<Path, String>()
        val pendingMoves = mutableListOf<Pair<Path, Path>>()
        val roots = Forge1122BackportJavaLayout.resourceRoots(project)
        val classRenames = sdkContext.mappings.classRenames

        for (root in roots) {
            // 1. mcmod.info (mcversion, acceptedMinecraftVersions, and case-sensitive Forge 1.8.9 modid "Forge" vs 1.12.2 "forge")
            val mcmod = ProjectFileJournal.child(root, "mcmod.info")
            if (Files.isRegularFile(mcmod)) {
                val before = staging.readUtf8(mcmod)
                val after = Regex("""("mcversion"\s*:\s*")1\.12(?:\.2)?(")""")
                    .replace(before) { m -> "${m.groupValues[1]}1.8.9${m.groupValues[2]}" }
                    .let { s ->
                        Regex("""("acceptedMinecraftVersions"\s*:\s*")[^"]*1\.12[^"]*(")""")
                            .replace(s) { m -> "${m.groupValues[1]}[1.8.9]${m.groupValues[2]}" }
                    }
                    .let { s ->
                        Regex("""("(?:requiredMods|dependencies)"\s*:\s*\[(?:[^"\\]|"(?:\\.|[^"\\])*")*?\])""")
                            .replace(s) { arrMatch ->
                                Regex(""""[Ff]orge(?:@[^"]*)?"""").replace(arrMatch.value) { m ->
                                    m.value.replaceFirst("\"forge", "\"Forge")
                                        .replace(Regex("""(?:12|13|14)\.\d+\.\d+\.\d+"""), "11.15.1.2318")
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
            val mcmeta = ProjectFileJournal.child(root, "pack.mcmeta")
            if (Files.isRegularFile(mcmeta)) {
                val before = staging.readUtf8(mcmeta)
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
            val assetsDir = ProjectFileJournal.child(root, "assets")
            if (Files.isDirectory(assetsDir)) {
                val files = Files.walk(assetsDir).use { s ->
                    s.filter { Files.isRegularFile(ProjectFileJournal.checked(it), java.nio.file.LinkOption.NOFOLLOW_LINKS) }.sorted().toList()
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
                                    if (targetName != fileName) {
                                        require(Files.notExists(ProjectFileJournal.checked(targetFile), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                                            "Unverified or occupied language destination"
                                        }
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

            // 4. Relocate class names and validate 1.8.9 stable_22 SRG entries in Access Transformer configs (*_at.cfg / accesstransformer.cfg)
            val mappings = sdkContext.mappings
            val sourceIndex = sdkContext.sourceIndex
            val targetIndex = sdkContext.targetIndex
            val atDirs = listOf(root, ProjectFileJournal.child(root, "META-INF")).filter { Files.isDirectory(it) }
            for (atDir in atDirs) {
                Files.list(atDir).use { stream ->
                    stream.filter {
                        Files.isRegularFile(ProjectFileJournal.checked(it), java.nio.file.LinkOption.NOFOLLOW_LINKS) && (it.fileName.toString().endsWith("_at.cfg") ||
                            it.fileName.toString() == "accesstransformer.cfg")
                    }
                        .sorted()
                        .toList()
                }.forEach { atFile ->
                    val relAt = project.relativize(atFile)
                    val before = staging.readUtf8(atFile)
                    val nl = if ("\r\n" in before) "\r\n" else "\n"
                    val hasTrailingNl = before.endsWith("\n")
                    val lines = before.replace("\r\n", "\n").split("\n").let { if (hasTrailingNl) it.dropLast(1) else it }
                    val outLines = mutableListOf<String>()
                    lines.forEachIndexed { idx, rawLine ->
                        val lineNo = idx + 1
                        val m = AT_ENTRY_RE.matchEntire(rawLine)
                        if (m == null) {
                            outLines += rawLine
                            return@forEachIndexed
                        }
                        val prefix = m.groupValues[1]
                        val origCls = m.groupValues[2]
                        val memberToken = m.groupValues[3]
                        val trailing = m.groupValues[4]
                        val commentText = m.groupValues[5].trim()
                        val mappedCls = classRenames[origCls] ?: origCls

                        if (memberToken.isNotEmpty() && SRG_FIELD_RE.matches(memberToken) &&
                            memberToken !in mappings.srgToMcpFields &&
                            targetIndex?.findField(mappedCls, memberToken) == null
                        ) {
                            val commentMcp = commentText.takeWhile { it.isLetterOrDigit() || it == '_' }
                            val alreadyPublicOn189 = commentMcp.isNotEmpty() &&
                                "-f" !in prefix &&
                                sourceIndex?.findField(origCls, commentMcp) != null &&
                                targetIndex?.publicField(mappedCls, commentMcp) != null
                            if (alreadyPublicOn189) {
                                outLines += "# modporter: redundant on Forge 1.8.9 (already public): $mappedCls $commentMcp"
                                return@forEachIndexed
                            }
                            refusals += Forge1122BackportNameResolution.refusal(
                                RULE_AT_RELOCATE, relAt, lineNo,
                                RefusalCategory.MISSING_TARGET_SDK,
                                "Access Transformer field '$mappedCls $memberToken' does not exist in Forge 1.8.9 stable_22 SRG mappings",
                            )
                            outLines += rawLine
                            return@forEachIndexed
                        }
                        if (memberToken.startsWith("func_")) {
                            val srgMethod = memberToken.substringBefore('(')
                            if (SRG_METHOD_RE.matches(srgMethod) &&
                                srgMethod !in mappings.srgToMcpMethods &&
                                targetIndex?.findMethodsByName(mappedCls, srgMethod).orEmpty().isEmpty()
                            ) {
                                refusals += Forge1122BackportNameResolution.refusal(
                                    RULE_AT_RELOCATE, relAt, lineNo,
                                    RefusalCategory.MISSING_TARGET_SDK,
                                    "Access Transformer method '$mappedCls $srgMethod' does not exist in Forge 1.8.9 stable_22 SRG mappings",
                                )
                                outLines += rawLine
                                return@forEachIndexed
                            }
                        }
                        val rebuilt = buildString {
                            append(prefix).append(mappedCls)
                            if (memberToken.isNotEmpty()) append(' ').append(memberToken)
                            append(trailing)
                        }
                        outLines += rebuilt
                    }
                    val after = outLines.joinToString(nl) + (if (hasTrailingNl) nl else "")
                    if (after != before) {
                        changes += Change(
                            relAt, 1,
                            "Migrate Access Transformer classes and strip verified redundant 1.12.2-only public field entries for Forge 1.8.9",
                            "1.12.2 AT", "1.8.9 AT", Confidence.HIGH, RULE_AT_RELOCATE,
                        )
                        pendingWrites[atFile] = after
                    }
                }
            }
        }

        // Cross-pass atomic staging: stage in memory only; ValidationPass.apply() flushes once if all passes succeed.
        if (refusals.isEmpty()) {
            for ((path, content) in pendingWrites) {
                staging.stageWrite(path, content)
            }
            for ((src, dst) in pendingMoves) {
                staging.stageMove(src, dst)
            }
        } else {
            staging.markBlocked()
        }

        return PassResult(
            name,
            if (refusals.isEmpty()) changes else emptyList(),
            refusals = refusals,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
