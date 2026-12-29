package com.modporter.rules.forge1182to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

/**
 * Downgrades Forge 1.18.2 pack.mcmeta (resource pack format 8 -> 6, data pack format 9 -> 6)
 * and explicitly refuses 1.17/1.18-only vanilla resource IDs or negative-height worldgen JSON.
 */
internal class Forge1182ToForge1165ResourcePass(
    private val sdkContext: Forge1182BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.18.2 -> 1.16.5 Resource & Data JSON backport"
    override val order = 20
    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_ACCESS_TRANSFORMER,
        RULE_UNSUPPORTED_117_118_RESOURCE,
    )

    companion object {
        const val RULE_PACK_MCMETA = "forge1182-1165.resource.pack-mcmeta"
        const val RULE_ACCESS_TRANSFORMER = "forge1182-1165.resource.access-transformer"
        const val RULE_UNSUPPORTED_117_118_RESOURCE = "forge1182-1165.refusal.unsupported-117-118-resource"
        private val prettyJson = Json { prettyPrint = true }
        private val AT_MODIFIER_RE = Regex("""^(?:public|protected|private|default)(?:[+-]f)?$""")
        private val SRG_1182_FIELD_RE = Regex("""^f_\d+_$""")
        private val SRG_1182_METHOD_RE = Regex("""^m_\d+_$""")
        private val SRG_1165_FIELD_RE = Regex("""^field_\d+_[a-zA-Z0-9_]+$""")
        private val SRG_1165_METHOD_RE = Regex("""^func_\d+_[a-zA-Z0-9_]+$""")

        /** Verified 1.18.2 *Tags string wrapper methods returning TagKey -> 1.16.5 SRG returning ITag$INamedTag. */
        private val AT_TAG_WRAPPER_METHODS = mapOf(
            ("net.minecraft.tags.BlockTags" to "m_203846_") to ("func_199894_a" to "makeWrapperTag"),
            ("net.minecraft.tags.BlockTags" to "create") to ("func_199894_a" to "makeWrapperTag"),
            ("net.minecraft.tags.BlockTags" to "bind") to ("func_199894_a" to "makeWrapperTag"),
            ("net.minecraft.tags.ItemTags" to "m_203854_") to ("func_199901_a" to "makeWrapperTag"),
            ("net.minecraft.tags.ItemTags" to "bind") to ("func_199901_a" to "makeWrapperTag"),
            ("net.minecraft.tags.FluidTags" to "m_203850_") to ("func_206956_a" to "makeWrapperTag"),
            ("net.minecraft.tags.FluidTags" to "create") to ("func_206956_a" to "makeWrapperTag"),
            ("net.minecraft.tags.FluidTags" to "bind") to ("func_206956_a" to "makeWrapperTag"),
            ("net.minecraft.tags.EntityTypeTags" to "m_203848_") to ("func_232896_a_" to "getTagById"),
            ("net.minecraft.tags.EntityTypeTags" to "create") to ("func_232896_a_" to "getTagById"),
            ("net.minecraft.tags.EntityTypeTags" to "bind") to ("func_232896_a_" to "getTagById"),
        )
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (!sdkContext.deferFlush) sdkContext.resetRunState()
        sdkContext.bind(project)
        val paths = ProjectPaths(project)
        if (sdkContext.sdkPair == null) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val pendingWrites = LinkedHashMap<Path, String>()

        for (root in Forge1182BackportJavaLayout.resourceRoots(project)) {
            val mcmeta = paths.check(root.resolve("pack.mcmeta"))
            if (Files.isRegularFile(mcmeta)) {
                val before = sdkContext.readText(mcmeta)
                val (after, refusal) = rewritePackMcmeta(before)
                if (refusal != null) {
                    errors += "${project.relativize(mcmeta)}: $refusal"
                } else if (after != before) {
                    changes += Change(
                        project.relativize(mcmeta),
                        1,
                        "Backport pack.mcmeta pack_format to 6 (data/res 1.16.5)",
                        "pack_format 8 / data 9",
                        "pack_format 6",
                        Confidence.HIGH,
                        RULE_PACK_MCMETA,
                    )
                    pendingWrites[mcmeta] = after
                }
            }

            // Reverse-map Forge Access Transformers (META-INF/accesstransformer.cfg and *_at.cfg)
            val metaInf = paths.check(root.resolve("META-INF"))
            val sourceIndex = sdkContext.sourceIndex
            val targetIndex = sdkContext.targetIndex
            if (Files.isDirectory(metaInf) && sourceIndex != null && targetIndex != null) {
                Files.list(metaInf).use { stream ->
                    stream.filter {
                        Files.isRegularFile(paths.check(it)) && (
                            it.fileName.toString() == "accesstransformer.cfg" ||
                                it.fileName.toString().endsWith("_at.cfg")
                            )
                    }.sorted().forEach { atFile ->
                        val rel = project.relativize(atFile)
                        val before = sdkContext.readText(atFile)
                        val fileErrors = mutableListOf<String>()
                        val after = rewriteAccessTransformer(before, rel, sourceIndex, targetIndex, sdkContext.mappings, fileErrors)
                        errors += fileErrors
                        if (fileErrors.isEmpty() && after != before) {
                            changes += Change(
                                rel,
                                1,
                                "Backport Forge 1.18.2 Access Transformer entries to 1.16.5 MCP/SRG",
                                "1.18.2 AT",
                                "1.16.5 AT",
                                Confidence.HIGH,
                                RULE_ACCESS_TRANSFORMER,
                            )
                            pendingWrites[atFile] = after
                        }
                    }
                }
            }

            // Scan data/ and assets/ JSON files for 1.17/1.18-only vanilla IDs and negative min_y worldgen
            for (sub in listOf("data", "assets")) {
                val subDir = paths.check(root.resolve(sub))
                if (!Files.isDirectory(subDir)) continue
                Files.walk(subDir).use { stream ->
                    stream.filter { Files.isRegularFile(paths.check(it)) && it.fileName.toString().endsWith(".json") }
                        .sorted()
                        .forEach { jsonFile ->
                            val rel = project.relativize(jsonFile).toString().replace('\\', '/')
                            // This scan only searches ASCII identifiers. Never transcode a user's language file.
                            val text = sdkContext.readText(jsonFile)
                            for (resId in Forge1182ToForge1165Mappings.UNSUPPORTED_117_118_RESOURCE_IDS) {
                                if (Regex(""""${Regex.escape(resId)}"""").containsMatchIn(text)) {
                                    errors += "$rel: [NON_LOSSLESS_FEATURE] references 1.17/1.18-only vanilla ID '$resId' (no 1.16.5 equivalent)"
                                }
                            }
                            if ("/worldgen/" in "/$rel") {
                                val minYMatch = Regex(""""min_y"\s*:\s*(-\d+)""").find(text)
                                if (minYMatch != null) {
                                    errors += "$rel: [NON_LOSSLESS_FEATURE] uses negative world height min_y=${minYMatch.groupValues[1]} (1.16.5 requires y >= 0)"
                                }
                            }
                            if ("/worldgen/placed_feature/" in "/$rel") {
                                errors += "$rel: [NON_LOSSLESS_FEATURE] 1.18 placed_feature worldgen schema cannot be losslessly backported to 1.16.5"
                            }
                        }
                }
            }
        }

        val published = sdkContext.commitOrStage(pendingWrites, changes, apply, errors.isNotEmpty())
        return PassResult(name, published, errors, registeredRuleIds = registeredRuleIds)
    }

    internal fun rewritePackMcmeta(source: String): Pair<String, String?> {
        val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull()
            ?: return source to "Invalid JSON in pack.mcmeta"
        val packObj = parsed["pack"] as? JsonObject
            ?: return source to "Missing 'pack' object in pack.mcmeta"

        val reviewed = mapOf("pack_format" to "8", "forge:data_pack_format" to "9", "forge:resource_pack_format" to "8")
        // JsonObject keeps the last duplicate. Count decoded key tokens before trusting its view.
        val keys = Regex("""("(?:[^"\\]|\\.)*")\s*(?=:)""").findAll(source).map {
            (Json.parseToJsonElement(it.groupValues[1]) as JsonPrimitive).content
        }.groupingBy { it }.eachCount()
        if (keys["pack"] != 1 || reviewed.keys.any { (keys[it] ?: 0) != (if (it in packObj) 1 else 0) }) {
            return source to "Duplicate or misplaced pack format metadata"
        }
        for ((key, expected) in reviewed) {
            if (key != "pack_format" && key !in packObj) continue
            val value = packObj[key] as? JsonPrimitive
            if (value == null || value.isString || value.content != expected) {
                return source to "Missing or invalid $key in pack.mcmeta (expected integer $expected)"
            }
        }
        val updatedPack = LinkedHashMap<String, JsonElement>(packObj)
        updatedPack["pack_format"] = JsonPrimitive(6)
        updatedPack.remove("forge:data_pack_format")
        updatedPack.remove("forge:resource_pack_format")
        val updatedRoot = LinkedHashMap<String, JsonElement>(parsed)
        updatedRoot["pack"] = JsonObject(updatedPack)
        return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedRoot)) + "\n" to null
    }

    internal fun rewriteAccessTransformer(
        source: String,
        rel: Path,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        mappings: Forge1182ToForge1165Mappings,
        errors: MutableList<String>,
    ): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        val outLines = mutableListOf<String>()
        val lines = source.lines()
        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val hashIdx = rawLine.indexOf('#')
            val codePart = (if (hashIdx >= 0) rawLine.substring(0, hashIdx) else rawLine).trim()
            val commentSuffix = if (hashIdx >= 0) " " + rawLine.substring(hashIdx).trimEnd() else ""
            if (codePart.isEmpty()) {
                outLines += rawLine
                continue
            }
            val tokens = codePart.split(Regex("\\s+"))
            if (tokens.size !in 2..3 || !AT_MODIFIER_RE.matches(tokens[0])) {
                outLines += rawLine
                continue
            }
            val modifier = tokens[0]
            val owner1182 = tokens[1]
            val memberToken = tokens.getOrNull(2)
            val isSdkClass = sourceIndex.has(owner1182) ||
                owner1182.startsWith("net.minecraft.") ||
                owner1182.startsWith("net.minecraftforge.") ||
                owner1182.startsWith("com.mojang.")
            if (!isSdkClass) {
                outLines += rawLine
                continue
            }

            val unsupported = mappings.unsupportedFeatureReason(owner1182)
            if (unsupported != null) {
                errors += "$rel:$lineNum: [NON_LOSSLESS_FEATURE] Access Transformer targets 1.17/1.18-only class '$owner1182': $unsupported"
                outLines += rawLine
                continue
            }
            val excl = mappings.classExclusion(owner1182)
            if (excl != null) {
                errors += "$rel:$lineNum: [AMBIGUOUS_TARGET] Access Transformer target class '$owner1182' has ambiguous reverse mapping (${excl.reason})"
                outLines += rawLine
                continue
            }
            val tgtOwner = mappings.mapClassName(owner1182, targetIndex, dotInner = false)
                ?: owner1182.takeIf { targetIndex.has(it) }
            if (tgtOwner == null) {
                errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer target class '$owner1182' not found in 1.16.5 target SDK"
                outLines += rawLine
                continue
            }

            if (memberToken == null || memberToken == "*" || memberToken == "*()") {
                val suffix = memberToken?.let { " $it" } ?: ""
                outLines += "$modifier $tgtOwner$suffix$commentSuffix"
                continue
            }

            val paren = memberToken.indexOf('(')
            if (paren >= 0) {
                val mName = memberToken.substring(0, paren)
                val desc1182 = memberToken.substring(paren)
                if (desc1182 == "(Ljava/lang/String;)Lnet/minecraft/tags/TagKey;") {
                    val tagTarget = AT_TAG_WRAPPER_METHODS[owner1182 to mName]
                    if (tagTarget != null) {
                        val (targetSrg, targetMcp) = tagTarget
                        val targetDesc = "(Ljava/lang/String;)Lnet/minecraft/tags/ITag\$INamedTag;"
                        val verified = targetIndex.findMethod(tgtOwner, targetMcp, "(Ljava/lang/String;)")?.desc == targetDesc ||
                            targetIndex.findMethod(tgtOwner, targetSrg, "(Ljava/lang/String;)")?.desc == targetDesc
                        if (verified) {
                            outLines += "$modifier $tgtOwner $targetSrg$targetDesc$commentSuffix"
                            continue
                        }
                    }
                }
                val (desc1165, descErr) = mappings.mapJvmMethodDescriptor(desc1182, targetIndex)
                if (desc1165 == null) {
                    errors += "$rel:$lineNum: Access Transformer method '$owner1182 $memberToken': $descErr"
                    outLines += rawLine
                    continue
                }
                val mappedParams = desc1165.substring(0, desc1165.indexOf(')') + 1)
                val mappedMethod: String? = when {
                    mName == "<init>" -> {
                        if (targetIndex.declaredMethods(tgtOwner).any { it.name == "<init>" && it.params == mappedParams }) {
                            "<init>"
                        } else {
                            errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer constructor '$tgtOwner.<init>$desc1165' not found in 1.16.5 target SDK"
                            null
                        }
                    }
                    SRG_1182_METHOD_RE.matches(mName) -> {
                        val lookup = mappings.lookupSrgMethod(mName, owner1182, desc1182, sourceIndex)
                        when (lookup.status) {
                            Forge1182ToForge1165Mappings.SrgLookupStatus.AMBIGUOUS -> {
                                errors += "$rel:$lineNum: [AMBIGUOUS_TARGET] Access Transformer method '$owner1182#$mName' has ambiguous 1.16.5 SRG targets: ${lookup.candidates}"
                                null
                            }
                            Forge1182ToForge1165Mappings.SrgLookupStatus.MISSING -> {
                                errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer 1.18.2 SRG method '$owner1182#$mName$desc1182' has no verified 1.16.5 SRG mapping"
                                null
                            }
                            Forge1182ToForge1165Mappings.SrgLookupStatus.FOUND -> {
                                val entry = lookup.entry!!
                                val mcpCand = entry.mcp1165.ifEmpty { entry.mojName }
                                val verified = targetIndex.findMethod(tgtOwner, mcpCand, mappedParams)?.desc == desc1165 ||
                                    targetIndex.findMethod(tgtOwner, entry.srg1165, mappedParams)?.desc == desc1165
                                if (!verified) {
                                    errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer method '$owner1182#$mName' mapped to '$tgtOwner#${entry.srg1165}$desc1165' missing from 1.16.5 target SDK"
                                    null
                                } else {
                                    entry.srg1165
                                }
                            }
                        }
                    }
                    SRG_1165_METHOD_RE.matches(mName) -> mName
                    else -> {
                        var found: String? = null
                        for (anc in sourceIndex.ancestors(owner1182)) {
                            val rev = mappings.methodRenames[Forge1182ToForge1165Mappings.MethodKey(anc, mName, desc1182)]
                            if (rev != null) {
                                found = rev.srgName.ifEmpty { rev.mcpName }
                                break
                            }
                        }
                        if (found != null) {
                            found
                        } else if (targetIndex.findMethod(tgtOwner, mName, mappedParams)?.desc == desc1165) {
                            mName
                        } else {
                            errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer method '$owner1182#$mName$desc1182' has no verified 1.16.5 target on '$tgtOwner'"
                            null
                        }
                    }
                }
                if (mappedMethod == null) {
                    outLines += rawLine
                } else {
                    outLines += "$modifier $tgtOwner $mappedMethod$desc1165$commentSuffix"
                }
            } else {
                val mappedField: String? = when {
                    SRG_1182_FIELD_RE.matches(memberToken) -> {
                        val lookup = mappings.lookupSrgField(memberToken, owner1182, sourceIndex)
                        when (lookup.status) {
                            Forge1182ToForge1165Mappings.SrgLookupStatus.AMBIGUOUS -> {
                                errors += "$rel:$lineNum: [AMBIGUOUS_TARGET] Access Transformer field '$owner1182#$memberToken' has ambiguous 1.16.5 SRG targets: ${lookup.candidates}"
                                null
                            }
                            Forge1182ToForge1165Mappings.SrgLookupStatus.MISSING -> {
                                errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer 1.18.2 SRG field '$owner1182#$memberToken' has no verified 1.16.5 SRG mapping"
                                null
                            }
                            Forge1182ToForge1165Mappings.SrgLookupStatus.FOUND -> {
                                val entry = lookup.entry!!
                                val mcpCand = entry.mcp1165.ifEmpty { entry.mojName }
                                val verified = targetIndex.findField(tgtOwner, mcpCand) != null ||
                                    targetIndex.findField(tgtOwner, entry.srg1165) != null
                                if (!verified) {
                                    errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer field '$owner1182#$memberToken' mapped to '$tgtOwner#${entry.srg1165}' missing from 1.16.5 target SDK"
                                    null
                                } else {
                                    entry.srg1165
                                }
                            }
                        }
                    }
                    SRG_1165_FIELD_RE.matches(memberToken) -> memberToken
                    else -> {
                        var found: String? = null
                        for (anc in sourceIndex.ancestors(owner1182)) {
                            val rev = mappings.fieldRenames[anc to memberToken]
                            if (rev != null) {
                                found = rev.srgName.ifEmpty { rev.mcpName }
                                break
                            }
                        }
                        if (found != null) {
                            found
                        } else if (targetIndex.findField(tgtOwner, memberToken) != null) {
                            memberToken
                        } else {
                            errors += "$rel:$lineNum: [MISSING_TARGET_SDK] Access Transformer field '$owner1182#$memberToken' has no verified 1.16.5 target on '$tgtOwner'"
                            null
                        }
                    }
                }
                if (mappedField == null) {
                    outLines += rawLine
                } else {
                    outLines += "$modifier $tgtOwner $mappedField$commentSuffix"
                }
            }
        }
        var result = outLines.joinToString(nl)
        if (source.endsWith("\n") && !result.endsWith("\n")) result += nl
        return result
    }
}
